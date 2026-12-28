package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.OptionalLong;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.async.ResponsePublisher;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** The private store of file contents. A key is written once and never rewritten. */
@Component
public class ContentStore {

  private static final String ONLY_IF_THE_KEY_IS_NEW = "*";

  // The SDK repeats its other calls itself, but hands a streamed read's first failure straight on.
  private static final Retry CONNECTING_AGAIN = Retry.backoff(2, Duration.ofMillis(100))
      .filter(IOException.class::isInstance)
      .onRetryExhaustedThrow((_, attempts) -> attempts.failure());

  private static final Logger LOG = LoggerFactory.getLogger(ContentStore.class);

  private final S3AsyncClient client;
  private final StoreProperties properties;
  private final Semaphore uploadSlots;
  private final Semaphore downloadSlots;

  ContentStore(S3AsyncClient client, StoreProperties properties) {
    this.client = client;
    this.properties = properties;
    this.uploadSlots = new Semaphore(properties.uploadsAtOnce());
    this.downloadSlots = new Semaphore(properties.downloadsAtOnce());
  }

  /**
   * Stores the bytes under a new key and answers the store's tag for them. On a failure or a cancellation it deletes
   * the key again: the store may have received everything before the failure.
   */
  public Mono<String> write(String storageKey, OptionalLong declaredLength, Flux<ByteBuffer> bytes) {
    Mono<String> written = Mono.usingWhen(
        Mono.just(storageKey),
        key -> put(key, declaredLength, bytes),
        _ -> Mono.empty(),
        (key, _) -> discard(key),
        this::discard);

    // The SDK gathers parts in memory for every upload, so unbounded uploads would exhaust the heap.
    return inASlotOf(uploadSlots, written)
        .onErrorMap(ContentStore::isFailureOfTheStore, this::unavailable);
  }

  public Mono<Void> inADownloadSlot(Mono<Void> download) {
    return inASlotOf(downloadSlots, download);
  }

  public Mono<Flux<ByteBuffer>> open(String storageKey) {
    return opened(objectAt(storageKey).build());
  }

  public Mono<Flux<ByteBuffer>> open(String storageKey, ByteSpan span) {
    return opened(partOf(storageKey, span));
  }

  /** Gathers the first bytes in memory, so the caller must bound the count. */
  public Mono<byte[]> bytesOf(String storageKey, int count) {
    GetObjectRequest firstBytes = partOf(storageKey, new ByteSpan(0, count - 1L));

    return received(firstBytes)
        .flatMap(bytes -> gathered(bytes, count))
        .onErrorMap(NoSuchKeyException.class, absence -> missing(storageKey, absence))
        .onErrorMap(ContentStore::isRefusalOfOneObject, ReadRefusedException::new)
        .onErrorMap(ContentStore::isFailureOfARead, this::unavailable);
  }

  public Mono<byte[]> wholeOf(String storageKey) {
    GetObjectRequest wholeObject = objectAt(storageKey).build();

    return Mono.fromFuture(() -> client.getObject(wholeObject, AsyncResponseTransformer.toBytes()))
        .retryWhen(CONNECTING_AGAIN)
        .timeout(properties.callTimeout())
        .map(ResponseBytes::asByteArray)
        .onErrorMap(NoSuchKeyException.class, absence -> missing(storageKey, absence))
        .onErrorMap(ContentStore::isFailureOfARead, this::unavailable);
  }

  /** Succeeds for a key that holds nothing. */
  public Mono<Void> delete(String storageKey) {
    DeleteObjectRequest deletion = DeleteObjectRequest.builder()
        .bucket(properties.bucket())
        .key(storageKey)
        .overrideConfiguration(this::limitedInTime)
        .build();

    return Mono.fromFuture(() -> client.deleteObject(deletion))
        .onErrorMap(ContentStore::isRefusalOfOneObject, DeletionRefusedException::new)
        .onErrorMap(ContentStore::isFailureOfTheStore, this::unavailable)
        .then();
  }

  // Empty for a key that holds nothing.
  Mono<Optional<String>> tagOf(String storageKey) {
    HeadObjectRequest description = HeadObjectRequest.builder()
        .bucket(properties.bucket())
        .key(storageKey)
        .overrideConfiguration(this::limitedInTime)
        .build();

    return Mono.fromFuture(() -> client.headObject(description))
        .map(object -> Optional.of(object.eTag()))
        .onErrorReturn(NoSuchKeyException.class, Optional.empty())
        .onErrorMap(ContentStore::isRefusalOfOneObject, ReadRefusedException::new)
        .onErrorMap(ContentStore::isFailureOfTheStore, this::unavailable);
  }

  Flux<StoredObject> objects() {
    ListObjectsV2Request listing = ListObjectsV2Request.builder()
        .bucket(properties.bucket())
        .maxKeys(properties.listingPageSize())
        .overrideConfiguration(this::limitedInTime)
        .build();

    return Flux.from(client.listObjectsV2Paginator(listing).contents())
        .map(object -> new StoredObject(object.key(), object.lastModified()))
        .onErrorMap(CompletionException.class, ContentStore::causeOf)
        .onErrorMap(ContentStore::isFailureOfTheStore, this::unavailable);
  }

  // No listing of objects shows these.
  Flux<UnfinishedUpload> unfinishedUploads() {
    ListMultipartUploadsRequest listing = ListMultipartUploadsRequest.builder()
        .bucket(properties.bucket())
        .maxUploads(properties.listingPageSize())
        .overrideConfiguration(this::limitedInTime)
        .build();

    return Flux.from(client.listMultipartUploadsPaginator(listing).uploads())
        .map(upload -> new UnfinishedUpload(upload.key(), upload.uploadId(), upload.initiated()))
        .onErrorMap(CompletionException.class, ContentStore::causeOf)
        .onErrorMap(ContentStore::isFailureOfTheStore, this::unavailable);
  }

  Mono<Void> abort(UnfinishedUpload upload) {
    AbortMultipartUploadRequest abortion = AbortMultipartUploadRequest.builder()
        .bucket(properties.bucket())
        .key(upload.storageKey())
        .uploadId(upload.uploadId())
        .overrideConfiguration(this::limitedInTime)
        .build();

    return Mono.fromFuture(() -> client.abortMultipartUpload(abortion))
        .then()
        .onErrorComplete(NoSuchUploadException.class)
        .onErrorMap(ContentStore::isRefusalOfOneObject, DeletionRefusedException::new)
        .onErrorMap(ContentStore::isFailureOfTheStore, this::unavailable);
  }

  /** Deletes bytes no row names. A failure is logged and swallowed: it leaves bytes nobody can reach. */
  public Mono<Void> discard(String storageKey) {
    return delete(storageKey)
        .onErrorResume(failure -> leftBehind(storageKey, failure));
  }

  Mono<String> put(String storageKey, OptionalLong declaredLength, Flux<ByteBuffer> bytes) {
    PutObjectRequest.Builder newObject = PutObjectRequest.builder()
        .bucket(properties.bucket())
        .key(storageKey)
        .ifNoneMatch(ONLY_IF_THE_KEY_IS_NEW);

    // Not a detail: the SDK sends a small object of a known length in one request, and an unknown one in parts.
    declaredLength.ifPresent(newObject::contentLength);

    return Mono.fromFuture(() -> client.putObject(newObject.build(), AsyncRequestBody.fromPublisher(bytes)))
        .map(PutObjectResponse::eTag);
  }

  private void limitedInTime(AwsRequestOverrideConfiguration.Builder call) {
    call.apiCallTimeout(properties.callTimeout());
  }

  private <T> Mono<T> inASlotOf(Semaphore slots, Mono<T> transfer) {
    return Mono.defer(() -> {
      if (!slots.tryAcquire()) {
        return Mono.error(atCapacity());
      }

      return transfer.doFinally(_ -> slots.release());
    });
  }

  private GetObjectRequest.Builder objectAt(String storageKey) {
    return GetObjectRequest.builder()
        .bucket(properties.bucket())
        .key(storageKey);
  }

  private GetObjectRequest partOf(String storageKey, ByteSpan span) {
    return objectAt(storageKey)
        .range("bytes=" + span.first() + "-" + span.last())
        .build();
  }

  private Mono<Flux<ByteBuffer>> opened(GetObjectRequest request) {
    return received(request)
        .onErrorMap(NoSuchKeyException.class, absence -> missing(request.key(), absence))
        .onErrorMap(ContentStore::isFailureOfARead, this::unavailable);
  }

  private Mono<Flux<ByteBuffer>> received(GetObjectRequest request) {
    AsyncResponseTransformer<GetObjectResponse, ResponsePublisher<GetObjectResponse>> asPublisher =
        AsyncResponseTransformer.toPublisher();

    return Mono.fromFuture(() -> client.getObject(request, asPublisher))
        .retryWhen(CONNECTING_AGAIN)
        .timeout(properties.callTimeout())
        .map(content -> Flux.from(content));
  }

  private static Mono<byte[]> gathered(Flux<ByteBuffer> bytes, int count) {
    return bytes
        .collect(() -> ByteBuffer.allocate(count), ByteBuffer::put)
        .map(gatheredBytes -> Arrays.copyOf(gatheredBytes.array(), gatheredBytes.position()));
  }

  private static ProblemConditionException missing(String storageKey, NoSuchKeyException absence) {
    LOG.atError()
        .addKeyValue("storageKey", storageKey)
        .log("The store holds no bytes for a version");

    return new ProblemConditionException(ProblemCondition.CONTENT_MISSING, absence);
  }

  private static Throwable causeOf(CompletionException wrappedByAPaginator) {
    Throwable cause = wrappedByAPaginator.getCause();

    if (cause == null) {
      return wrappedByAPaginator;
    }

    return cause;
  }

  // A connection that cannot be opened reaches a read as the bare IOException.
  private static boolean isFailureOfTheStore(Throwable failure) {
    return failure instanceof SdkException || failure instanceof IOException;
  }

  // A read is limited by timeout(), whose exception is not one of the SDK's.
  private static boolean isFailureOfARead(Throwable failure) {
    return failure instanceof TimeoutException || isFailureOfTheStore(failure);
  }

  private static boolean isRefusalOfOneObject(Throwable failure) {
    if (!(failure instanceof S3Exception answer)) {
      return false;
    }

    HttpStatusCode status = HttpStatusCode.valueOf(answer.statusCode());

    return status.is4xxClientError() && !status.isSameCodeAs(HttpStatus.TOO_MANY_REQUESTS);
  }

  private ProblemConditionException atCapacity() {
    return ProblemConditionException.retryableAfter(
        ProblemCondition.CONTENT_STORE_UNAVAILABLE, properties.retryAfter());
  }

  private ProblemConditionException unavailable(Throwable failure) {
    return ProblemConditionException.retryableAfter(
        ProblemCondition.CONTENT_STORE_UNAVAILABLE, properties.retryAfter(), failure);
  }

  private static Mono<Void> leftBehind(String storageKey, Throwable failure) {
    LOG.atWarn()
        .addKeyValue("storageKey", storageKey)
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("Bytes no version names could not be deleted; they stay in the store");

    return Mono.empty();
  }
}

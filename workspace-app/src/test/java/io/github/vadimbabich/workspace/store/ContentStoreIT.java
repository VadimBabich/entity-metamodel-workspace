package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** What the application needs of its store, checked against the image the local stack runs. */
@WorkspaceIntegrationTest
class ContentStoreIT {

  private static final int MEBIBYTE = 1024 * 1024;
  private static final int ONE_REQUEST = 300_000;
  private static final int SEVERAL_PARTS = 20 * MEBIBYTE;

  // Divides no part evenly, as bytes from a connection do not: with too small a buffer the client then waits for ever.
  private static final int CHUNK = 64 * 1024 - 8;

  private static final Duration LONGEST_CALL = Duration.ofSeconds(60);

  @Autowired
  ContentStore store;

  @Autowired
  StoreProperties properties;

  @ParameterizedTest
  @CsvSource({"300000, true", "300000, false", "20971520, true", "20971520, false"})
  void whatWasWrittenIsReadBack(int size, boolean lengthDeclared) {
    String key = newKey();
    byte[] content = randomBytes(size);
    OptionalLong declaredLength = lengthDeclared ? OptionalLong.of(size) : OptionalLong.empty();

    StepVerifier.create(store.write(key, declaredLength, chunksOf(content)))
        .assertNext(storedTag -> assertThat(storedTag).isNotBlank())
        .expectComplete()
        .verify(LONGEST_CALL);

    expectStored(key, content);
  }

  @ParameterizedTest
  @ValueSource(ints = {ONE_REQUEST, SEVERAL_PARTS})
  void aKeyIsWrittenOnce(int size) {
    String key = newKey();
    byte[] original = randomBytes(size);

    store.write(key, OptionalLong.of(size), chunksOf(original)).block(LONGEST_CALL);

    try (S3AsyncClient client = StoreConfiguration.builderFor(properties).build()) {
      ContentStore sameStore = new ContentStore(client, properties);

      StepVerifier.create(sameStore.put(key, OptionalLong.of(size), chunksOf(randomBytes(size))))
          .expectErrorSatisfies(refusal -> assertThat(statusOf(refusal)).isEqualTo(412))
          .verify(LONGEST_CALL);
    }

    expectStored(key, original);
  }

  @Test
  void aRangeIsReadAlone() {
    String key = newKey();
    byte[] content = randomBytes(ONE_REQUEST);

    store.write(key, OptionalLong.of(ONE_REQUEST), chunksOf(content)).block(LONGEST_CALL);

    StepVerifier.create(store.open(key, new ByteSpan(1000, 1999)).flatMap(ContentStoreIT::joined))
        .assertNext(read -> assertThat(read).isEqualTo(Arrays.copyOfRange(content, 1000, 2000)))
        .expectComplete()
        .verify(LONGEST_CALL);
  }

  @ParameterizedTest
  @ValueSource(ints = {ONE_REQUEST, SEVERAL_PARTS})
  void nothingStaysOfAWriteWhoseSourceFails(int sizeBeforeTheFailure) {
    String key = newKey();
    Flux<ByteBuffer> brokenOff = chunksOf(randomBytes(sizeBeforeTheFailure))
        .concatWith(Mono.error(new IllegalStateException("the client went away")));

    StepVerifier.create(store.write(key, OptionalLong.empty(), brokenOff))
        .expectError()
        .verify(LONGEST_CALL);

    expectMissing(key);
  }

  @Test
  void aDeletedKeyIsMissingAndDeletingItAgainSucceeds() {
    String key = newKey();

    store.write(key, OptionalLong.of(ONE_REQUEST), chunksOf(randomBytes(ONE_REQUEST))).block(LONGEST_CALL);

    StepVerifier.create(store.delete(key).then(store.delete(key)))
        .expectComplete()
        .verify(LONGEST_CALL);

    expectMissing(key);
  }

  @Test
  void aWrongSecretAndNoCredentialsAreRefused() {
    AwsBasicCredentials wrongSecret = AwsBasicCredentials.create(properties.accessKey(), "not-the-secret-key");

    expectForbidden(StaticCredentialsProvider.create(wrongSecret));
    expectForbidden(AnonymousCredentialsProvider.create());
  }

  @ParameterizedTest
  @ValueSource(ints = {ONE_REQUEST, SEVERAL_PARTS})
  void bytesTravelWithAChecksumAfterThem(int size) {
    WrittenRequests writtenRequests = new WrittenRequests();

    try (S3AsyncClient client = StoreConfiguration.builderFor(properties)
        .overrideConfiguration(calls -> calls.addExecutionInterceptor(writtenRequests))
        .build()) {
      new ContentStore(client, properties)
          .put(newKey(), OptionalLong.of(size), chunksOf(randomBytes(size)))
          .block(LONGEST_CALL);
    }

    assertThat(writtenRequests.carryingBytes()).isNotEmpty().allSatisfy(request -> {
      assertThat(request.firstMatchingHeader("x-amz-content-sha256")).contains("STREAMING-UNSIGNED-PAYLOAD-TRAILER");
      assertThat(request.firstMatchingHeader("x-amz-trailer")).contains("x-amz-checksum-crc32");
    });
  }

  @Test
  void aReaderSlowerThanTheCallTimeoutGetsEveryByte() {
    String key = newKey();
    byte[] content = randomBytes(SEVERAL_PARTS);
    Duration callTimeout = Duration.ofSeconds(1);

    store.write(key, OptionalLong.of(SEVERAL_PARTS), chunksOf(content)).block(LONGEST_CALL);

    try (S3AsyncClient client = StoreConfiguration.builderFor(properties).build()) {
      ContentStore impatientStore = new ContentStore(client, waitingAtMost(callTimeout));
      Flux<ByteBuffer> download = impatientStore.open(key).flatMapMany(Function.identity());
      List<ByteBuffer> received = new ArrayList<>();

      StepVerifier.create(download.doOnNext(received::add), 1)
          .expectNextCount(1)
          .thenAwait(callTimeout.multipliedBy(2))
          .thenRequest(Long.MAX_VALUE)
          .thenConsumeWhile(_ -> true)
          .expectComplete()
          .verify(LONGEST_CALL);

      assertThat(bytesOf(received)).isEqualTo(content);
    }
  }

  @Test
  void anUploadBeyondThoseAdmittedAtOnceIsRefusedUntilOneEnds() {
    try (S3AsyncClient client = StoreConfiguration.builderFor(properties).build()) {
      ContentStore storeForOne = new ContentStore(client, admitting(1));
      Disposable openUpload = storeForOne.write(newKey(), OptionalLong.empty(), Flux.never()).subscribe();

      StepVerifier.create(storeForOne.write(newKey(), OptionalLong.empty(), Flux.just(ByteBuffer.wrap(new byte[1]))))
          .expectErrorSatisfies(ContentStoreIT::isRetryable)
          .verify(LONGEST_CALL);

      openUpload.dispose();

      StepVerifier.create(storeForOne.write(newKey(), OptionalLong.empty(), Flux.just(ByteBuffer.wrap(new byte[1]))))
          .expectNextCount(1)
          .expectComplete()
          .verify(LONGEST_CALL);
    }
  }

  @Test
  void aStoreThatCannotBeReachedIsUnavailable() {
    URI nobodyListens = URI.create("http://127.0.0.1:1");

    try (S3AsyncClient client = StoreConfiguration.builderFor(properties).endpointOverride(nobodyListens).build()) {
      ContentStore unreachable = new ContentStore(client, properties);

      StepVerifier.create(unreachable.open(newKey()))
          .expectErrorSatisfies(ContentStoreIT::isRetryable)
          .verify(LONGEST_CALL);
      StepVerifier.create(unreachable.objects())
          .expectErrorSatisfies(ContentStoreIT::isRetryable)
          .verify(LONGEST_CALL);
      StepVerifier.create(unreachable.unfinishedUploads())
          .expectErrorSatisfies(ContentStoreIT::isRetryable)
          .verify(LONGEST_CALL);
      StepVerifier.create(unreachable.write(newKey(), OptionalLong.of(CHUNK), chunksOf(randomBytes(CHUNK))))
          .expectErrorSatisfies(ContentStoreIT::isRetryable)
          .verify(LONGEST_CALL);
    }
  }

  @Test
  @DisplayName("a listing goes on past its first page, to the last object")
  void aListingGoesOnPastItsFirstPage() {
    List<String> writtenKeys = new ArrayList<>();

    for (int written = 0; written < 5; written++) {
      String key = newKey();

      store.write(key, OptionalLong.of(1), chunksOf(randomBytes(1))).block(LONGEST_CALL);
      writtenKeys.add(key);
    }

    try (S3AsyncClient client = StoreConfiguration.builderFor(properties).build()) {
      ContentStore storeListingTwoAtOnce = new ContentStore(client, listingInPagesOf(2));

      StepVerifier.create(storeListingTwoAtOnce.objects().map(StoredObject::storageKey).collectList())
          .assertNext(listedKeys -> assertThat(listedKeys).containsAll(writtenKeys))
          .expectComplete()
          .verify(LONGEST_CALL);
    }
  }

  private StoreProperties admitting(int uploadsAtOnce) {
    return new StoreProperties(
        properties.endpoint(), properties.region(), properties.bucket(), properties.accessKey(),
        properties.secretKey(), properties.pathStyle(), properties.connectTimeout(), properties.callTimeout(),
        properties.idleTimeout(), properties.connections(), uploadsAtOnce, properties.downloadsAtOnce(),
        properties.retryAfter(), properties.listingPageSize());
  }

  private StoreProperties waitingAtMost(Duration callTimeout) {
    return new StoreProperties(
        properties.endpoint(), properties.region(), properties.bucket(), properties.accessKey(),
        properties.secretKey(), properties.pathStyle(), properties.connectTimeout(), callTimeout,
        properties.idleTimeout(), properties.connections(), properties.uploadsAtOnce(),
        properties.downloadsAtOnce(), properties.retryAfter(), properties.listingPageSize());
  }

  private StoreProperties listingInPagesOf(int listingPageSize) {
    return new StoreProperties(
        properties.endpoint(), properties.region(), properties.bucket(), properties.accessKey(),
        properties.secretKey(), properties.pathStyle(), properties.connectTimeout(), properties.callTimeout(),
        properties.idleTimeout(), properties.connections(), properties.uploadsAtOnce(),
        properties.downloadsAtOnce(), properties.retryAfter(), listingPageSize);
  }

  private static void isRetryable(Throwable failure) {
    assertThat(failure).isInstanceOfSatisfying(ProblemConditionException.class, refusal -> {
      assertThat(refusal.getBody().getType()).hasToString(ProblemTypes.CONTENT_STORE_UNAVAILABLE);
      assertThat(refusal.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
    });
  }

  private void expectForbidden(AwsCredentialsProvider credentials) {
    byte[] content = randomBytes(CHUNK);

    try (S3AsyncClient client = StoreConfiguration.builderFor(properties).credentialsProvider(credentials).build()) {
      StepVerifier.create(new ContentStore(client, properties).put(newKey(), OptionalLong.of(CHUNK), chunksOf(content)))
          .expectErrorSatisfies(refusal -> assertThat(statusOf(refusal)).isEqualTo(403))
          .verify(LONGEST_CALL);
    }
  }

  private void expectStored(String key, byte[] content) {
    StepVerifier.create(store.open(key).flatMap(ContentStoreIT::joined))
        .assertNext(read -> assertThat(Arrays.equals(read, content)).isTrue())
        .expectComplete()
        .verify(LONGEST_CALL);
  }

  private void expectMissing(String key) {
    StepVerifier.create(store.open(key))
        .expectErrorSatisfies(ContentStoreIT::isContentMissing)
        .verify(LONGEST_CALL);
  }

  private static void isContentMissing(Throwable failure) {
    assertThat(failure).isInstanceOfSatisfying(ProblemConditionException.class,
        refusal -> assertThat(refusal.getBody().getType()).hasToString(ProblemTypes.CONTENT_MISSING));
  }

  private static int statusOf(Throwable failure) {
    Throwable cause = failure;

    while (!(cause instanceof S3Exception)) {
      cause = cause.getCause();
      assertThat(cause).as("a store's answer behind %s", failure).isNotNull();
    }

    return ((S3Exception) cause).statusCode();
  }

  private static Mono<byte[]> joined(Flux<ByteBuffer> buffers) {
    return buffers.collectList().map(ContentStoreIT::bytesOf);
  }

  private static byte[] bytesOf(List<ByteBuffer> buffers) {
    int size = buffers.stream().mapToInt(ByteBuffer::remaining).sum();
    ByteBuffer joined = ByteBuffer.allocate(size);

    for (ByteBuffer buffer : buffers) {
      joined.put(buffer);
    }

    return joined.array();
  }

  private static Flux<ByteBuffer> chunksOf(byte[] content) {
    List<ByteBuffer> chunks = new ArrayList<>();

    for (int start = 0; start < content.length; start += CHUNK) {
      int length = Math.min(CHUNK, content.length - start);

      chunks.add(ByteBuffer.wrap(content, start, length).slice());
    }

    return Flux.fromIterable(chunks);
  }

  private static byte[] randomBytes(int size) {
    byte[] content = new byte[size];

    new Random(size).nextBytes(content);

    return content;
  }

  private static String newKey() {
    return "store-test/" + UUID.randomUUID();
  }

  private static final class WrittenRequests implements ExecutionInterceptor {

    private final List<SdkHttpRequest> sent = new CopyOnWriteArrayList<>();

    @Override
    public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
      sent.add(context.httpRequest());
    }

    private List<SdkHttpRequest> carryingBytes() {
      return sent.stream()
          .filter(request -> request.method().name().equals("PUT"))
          .filter(request -> request.firstMatchingHeader(HttpHeaders.CONTENT_LENGTH).isPresent())
          .toList();
    }
  }
}

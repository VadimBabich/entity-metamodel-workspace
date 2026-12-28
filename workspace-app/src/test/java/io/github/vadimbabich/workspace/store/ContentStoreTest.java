package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.core.async.ResponsePublisher;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@DisplayName("What the store adapter repeats and what it swallows")
class ContentStoreTest {

  private static final String KEY = "1/some-key";
  private static final UnfinishedUpload UPLOAD = new UnfinishedUpload(KEY, "upload-1", Instant.EPOCH);
  private static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);

  private final S3AsyncClient client = mock(S3AsyncClient.class);
  private final ContentStore store = new ContentStore(client, new StoreProperties(
      URI.create("http://localhost:7070"), "us-east-1", "bucket", "key", "secret", true, Duration.ofSeconds(2),
      CALL_TIMEOUT, Duration.ofSeconds(20), 50, 16, 32, Duration.ofSeconds(5), 1000));

  @Test
  void aReadWhoseConnectionFailsIsRepeated() {
    CompletableFuture<ResponsePublisher<GetObjectResponse>> refused =
        CompletableFuture.failedFuture(new IOException("connection refused"));
    CompletableFuture<ResponsePublisher<GetObjectResponse>> answered =
        CompletableFuture.completedFuture(mock());

    when(client.getObject(any(GetObjectRequest.class), anyTransformer()))
        .thenReturn(refused)
        .thenReturn(refused)
        .thenReturn(answered);

    StepVerifier.create(store.open(KEY)).expectNextCount(1).verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(ints = {403, 416})
  @DisplayName("bytes the store refuses for this object alone are a refusal, not a store that is away")
  void bytesTheStoreRefusesForOneObjectAreARefusal(int status) {
    when(client.getObject(any(GetObjectRequest.class), anyTransformer()))
        .thenReturn(CompletableFuture.failedFuture(answerOf(status)));

    StepVerifier.create(store.bytesOf(KEY, 10)).verifyError(ReadRefusedException.class);
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 500, 503})
  void bytesTheStoreCannotServeNowAreUnavailable(int status) {
    when(client.getObject(any(GetObjectRequest.class), anyTransformer()))
        .thenReturn(CompletableFuture.failedFuture(answerOf(status)));

    StepVerifier.create(store.bytesOf(KEY, 10))
        .expectErrorSatisfies(ContentStoreTest::isUnavailable)
        .verify(Duration.ofSeconds(5));
  }

  @Test
  @DisplayName("a tag the store refuses for this object alone is a refusal, not a store that is away")
  void aTagTheStoreRefusesForOneObjectIsARefusal() {
    when(client.headObject(any(HeadObjectRequest.class))).thenReturn(CompletableFuture.failedFuture(answerOf(403)));

    StepVerifier.create(store.tagOf(KEY)).verifyError(ReadRefusedException.class);
  }

  @Test
  void anUploadThatIsAlreadyGoneIsAborted() {
    when(client.abortMultipartUpload(any(AbortMultipartUploadRequest.class)))
        .thenReturn(CompletableFuture.failedFuture(NoSuchUploadException.builder().statusCode(404).build()));

    StepVerifier.create(store.abort(UPLOAD)).verifyComplete();
  }

  @Test
  @DisplayName("an abort the store refuses for this upload alone is a refusal, not a store that is away")
  void anAbortTheStoreRefusesForOneUploadIsARefusal() {
    when(client.abortMultipartUpload(any(AbortMultipartUploadRequest.class)))
        .thenReturn(CompletableFuture.failedFuture(answerOf(403)));

    StepVerifier.create(store.abort(UPLOAD)).verifyError(DeletionRefusedException.class);
  }

  private static S3Exception answerOf(int status) {
    return (S3Exception) S3Exception.builder().statusCode(status).message("answered " + status).build();
  }

  @Test
  void aReadThatTheStoreAnswersIsNotRepeated() {
    when(client.getObject(any(GetObjectRequest.class), anyTransformer()))
        .thenReturn(CompletableFuture.failedFuture(NoSuchKeyException.builder().build()));

    StepVerifier.create(store.open(KEY)).verifyError();

    verify(client, times(1)).getObject(any(GetObjectRequest.class), anyTransformer());
  }

  @Test
  void aReadTheStoreDoesNotAnswerInTimeIsAbortedAsUnavailable() {
    CompletableFuture<ResponsePublisher<GetObjectResponse>> unanswered = new CompletableFuture<>();

    when(client.getObject(any(GetObjectRequest.class), anyTransformer())).thenReturn(unanswered);

    StepVerifier.withVirtualTime(() -> store.open(KEY))
        .thenAwait(CALL_TIMEOUT)
        .expectErrorSatisfies(ContentStoreTest::isUnavailable)
        .verify(Duration.ofSeconds(5));

    assertThat(unanswered).isCancelled();
  }

  @ParameterizedTest
  @ValueSource(ints = {403, 503})
  @DisplayName("a whole object the store refuses is unavailable: only a read of the first bytes tells a refusal apart")
  void aWholeObjectTheStoreDoesNotServeIsUnavailable(int status) {
    when(client.getObject(any(GetObjectRequest.class), anyBytesTransformer()))
        .thenReturn(CompletableFuture.failedFuture(answerOf(status)));

    StepVerifier.create(store.wholeOf(KEY))
        .expectErrorSatisfies(ContentStoreTest::isUnavailable)
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void aWholeObjectTheStoreDoesNotSendInTimeIsUnavailable() {
    when(client.getObject(any(GetObjectRequest.class), anyBytesTransformer())).thenReturn(new CompletableFuture<>());

    StepVerifier.withVirtualTime(() -> store.wholeOf(KEY))
        .thenAwait(CALL_TIMEOUT)
        .expectErrorSatisfies(ContentStoreTest::isUnavailable)
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void aCallThatTransfersNoContentIsLimitedInTime() {
    when(client.deleteObject(any(DeleteObjectRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(DeleteObjectResponse.builder().build()));

    StepVerifier.create(store.delete(KEY)).verifyComplete();

    ArgumentCaptor<DeleteObjectRequest> deletion = ArgumentCaptor.forClass(DeleteObjectRequest.class);
    verify(client).deleteObject(deletion.capture());
    assertThat(deletion.getValue().overrideConfiguration())
        .hasValueSatisfying(call -> assertThat(call.apiCallTimeout()).contains(CALL_TIMEOUT));
  }

  @Test
  void anObjectTheStoreWillNotDeleteIsToldApartFromAStoreThatIsAway() {
    expectDeletionToFailWith(403, failure -> assertThat(failure).isInstanceOf(DeletionRefusedException.class));

    expectDeletionToFailWith(429, ContentStoreTest::isUnavailable);
    expectDeletionToFailWith(503, ContentStoreTest::isUnavailable);
  }

  @Test
  @DisplayName("discarding bytes nobody names succeeds although the store fails, deleting them does not")
  void discardingSwallowsAFailureOfTheStore() {
    when(client.deleteObject(any(DeleteObjectRequest.class)))
        .thenReturn(CompletableFuture.failedFuture(new IOException("connection refused")));

    StepVerifier.create(store.discard(KEY)).verifyComplete();
    StepVerifier.create(store.delete(KEY)).verifyError();
  }

  @Test
  @DisplayName("a write whose answer is lost, or that is cancelled, deletes its key: the store may have it all")
  void aWriteWithoutAnAnswerDeletesItsKey() {
    when(client.deleteObject(any(DeleteObjectRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(DeleteObjectResponse.builder().build()));
    when(client.putObject(any(PutObjectRequest.class), any(AsyncRequestBody.class)))
        .thenReturn(CompletableFuture.failedFuture(new IOException("connection reset")))
        .thenReturn(new CompletableFuture<>());

    StepVerifier.create(store.write(KEY, OptionalLong.empty(), Flux.empty())).verifyError();
    verify(client, times(1)).deleteObject(any(DeleteObjectRequest.class));

    StepVerifier.create(store.write(KEY, OptionalLong.empty(), Flux.empty())).thenCancel().verify();
    verify(client, times(2)).deleteObject(any(DeleteObjectRequest.class));
  }

  private void expectDeletionToFailWith(int storeStatus, Consumer<Throwable> expectedFailure) {
    AwsServiceException answer = S3Exception.builder().statusCode(storeStatus).message("refused").build();

    when(client.deleteObject(any(DeleteObjectRequest.class))).thenReturn(CompletableFuture.failedFuture(answer));

    StepVerifier.create(store.delete(KEY)).expectErrorSatisfies(expectedFailure).verify();
  }

  private static void isUnavailable(Throwable failure) {
    assertThat(failure).isInstanceOfSatisfying(ProblemConditionException.class, refusal ->
        assertThat(refusal.getBody().getType()).hasToString(ProblemTypes.CONTENT_STORE_UNAVAILABLE));
  }

  private static AsyncResponseTransformer<GetObjectResponse, ResponseBytes<GetObjectResponse>> anyBytesTransformer() {
    return any();
  }

  private static AsyncResponseTransformer<GetObjectResponse, ResponsePublisher<GetObjectResponse>> anyTransformer() {
    return any();
  }
}

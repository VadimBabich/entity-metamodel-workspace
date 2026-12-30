package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.TestImages;
import io.github.vadimbabich.workspace.support.TestTokens;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpHeaderNames;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.server.reactive.HttpHandler;
import org.springframework.http.server.reactive.ReactorHttpHandlerAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.Connection;
import reactor.netty.DisposableServer;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.HttpClientResponse;
import reactor.netty.http.server.HttpServer;
import reactor.test.StepVerifier;

/** What only a connection shows: a length without its bytes, a body without a length, and a sender that goes away. */
@WorkspaceIntegrationTest
@DisplayName("File contents over HTTP")
class ContentOverHttpIT {

  private static final int MEBIBYTE = 1024 * 1024;
  private static final int LIMIT_IN_MEBIBYTES = 100;
  private static final int REST_IN_MEBIBYTES = 10;
  private static final long DEFAULT_OF_A_USER = 1024L * MEBIBYTE;
  private static final int DOWNLOADS_AT_ONCE = 32;
  private static final int MORE_THAN_CONNECTIONS_BUFFER = 20;
  private static final Duration LONGEST_CALL = Duration.ofSeconds(60);

  @Autowired
  HttpHandler application;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  @Autowired
  ThumbnailSchedule thumbnails;

  private DisposableServer server;
  private HttpClient client;
  private String uploadPath;
  private Set<String> keysBefore;

  @BeforeEach
  void serveTheApplicationOnAPort() {
    uploadPath = filesPath(fixtures.seedAcmeWithFolder("Projects")) + "?name=large.bin";
    keysBefore = storedObjects.keys();
    server = HttpServer.create().host("127.0.0.1").port(0).handle(new ReactorHttpHandlerAdapter(application)).bindNow();

    String token = TestTokens.signedToken(ALICE, Instant.now().plusSeconds(60));

    client = HttpClient.create()
        .baseUrl("http://127.0.0.1:" + server.port())
        .headers(headers -> headers.set(HttpHeaderNames.AUTHORIZATION, "Bearer " + token));
  }

  @AfterEach
  void stopServing() {
    server.disposeNow();
  }

  @Test
  @DisplayName("a declared length over the limit is refused before the body is sent")
  void aDeclaredLengthOverTheLimitIsRefusedAtOnce() {
    long overTheLimit = (long) LIMIT_IN_MEBIBYTES * MEBIBYTE + 1;

    expectTooLarge(answerToADeclaredLengthOf(overTheLimit));
  }

  @Test
  @DisplayName("a body that grows past the limit without having declared a length is cut there, and nothing stays")
  void aBodyThatGrowsPastTheLimitIsCut() {
    Flux<ByteBuf> oneMebibyteTooMany = Flux.range(0, LIMIT_IN_MEBIBYTES + 1).map(_ -> zeros(MEBIBYTE));

    expectTooLarge(client.post().uri(uploadPath).send(oneMebibyteTooMany).responseSingle(Answer::of));
    expectNothingStored();
  }

  @Test
  @DisplayName("a declared length over what the user may still store is refused before the body is sent")
  void aDeclaredLengthOverTheRestIsRefusedAtOnce() {
    fixtures.limitUserStorage(fixtures.companyIdOf(ACME), ALICE, (long) REST_IN_MEBIBYTES * MEBIBYTE);

    Mono<Answer> answer = answerToADeclaredLengthOf((long) REST_IN_MEBIBYTES * MEBIBYTE + 1);

    expectOverQuota(answer, refusal -> assertThat(refusal)
        .contains("\"scope\":\"user\"", "\"limitBytes\":10485760", "\"usedBytes\":0", "\"requestedBytes\":10485761"));
  }

  @Test
  @DisplayName("without a limit of their own a user is refused at the default for users before the body is sent")
  void aDeclaredLengthOverTheRestOfTheDefaultIsRefusedAtOnce() {
    long folderId = fixtures.idOf(ACME, "Projects");
    fixtures.insertChildren(folderId, "kind_rank, name", "(1, 'stored.bin')");

    long storedFileId = fixtures.idOf(ACME, "stored.bin");
    fixtures.writeVersion(storedFileId, "acme/stored/1", 1, "2026-12-01T10:00:00Z");
    fixtures.run(versionBy(ALICE, storedFileId, DEFAULT_OF_A_USER - 1));

    expectOverQuota(answerToADeclaredLengthOf(2), refusal -> assertThat(refusal)
        .contains("\"scope\":\"user\"", "\"limitBytes\":1073741824", "\"usedBytes\":1073741823"));
  }

  @Test
  @DisplayName("a declared length over the file limit is too large, also when less than that may still be stored")
  void aDeclaredLengthOverBothLimitsIsTooLarge() {
    fixtures.limitUserStorage(fixtures.companyIdOf(ACME), ALICE, (long) REST_IN_MEBIBYTES * MEBIBYTE);

    expectTooLarge(answerToADeclaredLengthOf((long) LIMIT_IN_MEBIBYTES * MEBIBYTE + 1));
  }

  @Test
  @DisplayName("a declared length of exactly the file limit is judged by what may still be stored")
  void aDeclaredLengthOfTheFileLimitIsJudgedByTheRest() {
    fixtures.limitUserStorage(fixtures.companyIdOf(ACME), ALICE, (long) REST_IN_MEBIBYTES * MEBIBYTE);

    expectOverQuota(answerToADeclaredLengthOf((long) LIMIT_IN_MEBIBYTES * MEBIBYTE),
        refusal -> assertThat(refusal).contains("\"requestedBytes\":104857600"));
  }

  @Test
  @DisplayName("a body without a declared length is cut at what the company may still store, and nothing stays")
  void aBodyThatGrowsPastTheRestIsCut() {
    fixtures.limitCompanyStorage(fixtures.companyIdOf(ACME), (long) REST_IN_MEBIBYTES * MEBIBYTE);

    Flux<ByteBuf> twoMebibytesTooMany = Flux.range(0, REST_IN_MEBIBYTES + 2).map(_ -> zeros(MEBIBYTE));

    expectOverQuota(client.post().uri(uploadPath).send(twoMebibytesTooMany).responseSingle(Answer::of),
        refusal -> assertThat(refusal)
            .contains("\"scope\":\"company\"", "\"limitBytes\":10485760", "\"usedBytes\":0")
            .doesNotContain("requestedBytes"));
    expectNothingStored();
  }

  @Test
  void aFileOfSeveralPartsTravelsBothWays() {
    int mebibytes = 12;
    Flux<ByteBuf> body = Flux.range(0, mebibytes).map(_ -> zeros(MEBIBYTE));

    StepVerifier.create(client.post().uri(uploadPath).send(body).responseSingle(Answer::of))
        .assertNext(answer -> assertThat(answer.status()).isEqualTo(201))
        .expectComplete()
        .verify(LONGEST_CALL);

    Mono<Long> downloadedBytes = client.get().uri(contentPath(fixtures.idOf(ACME, "large.bin")))
        .responseContent()
        .map(ByteBuf::readableBytes)
        .reduce(0L, Long::sum);

    StepVerifier.create(downloadedBytes)
        .expectNext((long) mebibytes * MEBIBYTE)
        .expectComplete()
        .verify(LONGEST_CALL);
  }

  @Test
  @DisplayName("downloads that stand still leave room for an upload, and their slots return when their clients go")
  void downloadsThatStandStillLeaveRoomForAnUpload() {
    Flux<ByteBuf> largeFile = Flux.range(0, MORE_THAN_CONNECTIONS_BUFFER).map(_ -> zeros(MEBIBYTE));
    String smallUploadPath = uploadPath.replace("large.bin", "small.bin");

    client.post().uri(uploadPath).send(largeFile).responseSingle(Answer::of).block(LONGEST_CALL);

    String downloadPath = contentPath(fixtures.idOf(ACME, "large.bin"));
    List<Connection> standingStill = downloadsStandingStillAt(downloadPath);

    StepVerifier.create(client.get().uri(downloadPath).responseSingle(Answer::of))
        .assertNext(refusal -> {
          assertThat(refusal.status()).isEqualTo(503);
          assertThat(refusal.body()).contains(ProblemTypes.CONTENT_STORE_UNAVAILABLE);
        })
        .expectComplete()
        .verify(LONGEST_CALL);
    StepVerifier.create(client.post().uri(smallUploadPath).send(Mono.just(zeros(1))).responseSingle(Answer::of))
        .assertNext(answer -> assertThat(answer.status()).isEqualTo(201))
        .expectComplete()
        .verify(LONGEST_CALL);

    standingStill.forEach(Connection::dispose);

    expectDownloadedOnceASlotIsFree(downloadPath);
  }

  @Test
  @DisplayName("a thumbnail is read, with its length stated, while downloads that stand still hold every slot")
  void aThumbnailIsReadWhileEveryDownloadSlotIsTaken() {
    Flux<ByteBuf> largeFile = Flux.range(0, MORE_THAN_CONNECTIONS_BUFFER).map(_ -> zeros(MEBIBYTE));
    String pictureUploadPath = uploadPath.replace("large.bin", "picture.png");
    ByteBuf picture = Unpooled.wrappedBuffer(TestImages.imageOf("png", 600, 300));

    client.post().uri(uploadPath).send(largeFile).responseSingle(Answer::of).block(LONGEST_CALL);
    client.post().uri(pictureUploadPath).send(Mono.just(picture)).responseSingle(Answer::of).block(LONGEST_CALL);
    StepVerifier.create(thumbnails.makeThumbnails()).verifyComplete();

    List<Connection> standingStill = downloadsStandingStillAt(contentPath(fixtures.idOf(ACME, "large.bin")));
    String thumbnailPath = ListingRequests.thumbnailPath(fixtures.idOf(ACME, "picture.png"));
    Mono<String> statusAndLengthAgreement = client.get().uri(thumbnailPath)
        .responseSingle((response, body) -> body.asByteArray().map(png -> statusAndStatedLength(response, png)));

    StepVerifier.create(statusAndLengthAgreement)
        .expectNext("200, the stated length is the body's")
        .expectComplete()
        .verify(LONGEST_CALL);

    standingStill.forEach(Connection::dispose);
  }

  private static String statusAndStatedLength(HttpClientResponse response, byte[] body) {
    String statedLength = response.responseHeaders().get(HttpHeaderNames.CONTENT_LENGTH);

    if (String.valueOf(body.length).equals(statedLength)) {
      return response.status().code() + ", the stated length is the body's";
    }

    return response.status().code() + ", stated " + statedLength + " for " + body.length + " bytes";
  }

  @Test
  @DisplayName("a sender that goes away before its last byte leaves nothing behind")
  void aSenderThatGoesAwayLeavesNothing() {
    Flux<ByteBuf> brokenOff = Flux.range(0, 12).map(_ -> zeros(MEBIBYTE))
        .concatWith(Mono.error(new IllegalStateException("the sender goes away")));

    StepVerifier.create(client.post().uri(uploadPath).send(brokenOff).responseSingle(Answer::of))
        .expectError()
        .verify(LONGEST_CALL);

    expectNothingStored();
  }

  private List<Connection> downloadsStandingStillAt(String downloadPath) {
    Flux<Connection> answeredAndNotRead = client.get().uri(downloadPath)
        .responseConnection((response, connection) -> {
          assertThat(response.status().code()).isEqualTo(200);

          return Mono.just(connection);
        });

    List<Connection> connections = Flux.range(0, DOWNLOADS_AT_ONCE)
        .flatMap(_ -> answeredAndNotRead, DOWNLOADS_AT_ONCE)
        .collectList()
        .block(LONGEST_CALL);

    return Objects.requireNonNull(connections);
  }

  private void expectDownloadedOnceASlotIsFree(String downloadPath) {
    Mono<Integer> downloadedStatus = client.get().uri(downloadPath)
        .responseSingle((response, body) -> body.asByteArray().map(_ -> response.status().code()))
        .filter(status -> status == 200)
        .repeatWhenEmpty(attempts -> attempts.delayElements(Duration.ofMillis(100)));

    StepVerifier.create(downloadedStatus)
        .expectNext(200)
        .expectComplete()
        .verify(Duration.ofSeconds(15));
  }

  private Mono<Answer> answerToADeclaredLengthOf(long declaredBytes) {
    Flux<ByteBuf> bodyThatNeverComes = Flux.just(zeros(1)).concatWith(Flux.never());

    return client
        .headers(headers -> headers.set(HttpHeaderNames.CONTENT_LENGTH, declaredBytes))
        .post().uri(uploadPath).send(bodyThatNeverComes)
        .responseSingle(Answer::of);
  }

  private void expectOverQuota(Mono<Answer> answer, Consumer<String> requirementsOfTheBody) {
    StepVerifier.create(answer)
        .assertNext(refusal -> {
          assertThat(refusal.status()).isEqualTo(403);
          assertThat(refusal.body()).contains(ProblemTypes.QUOTA_EXCEEDED);
          requirementsOfTheBody.accept(refusal.body());
        })
        .expectComplete()
        .verify(LONGEST_CALL);
  }

  private void expectTooLarge(Mono<Answer> answer) {
    StepVerifier.create(answer)
        .assertNext(refusal -> {
          assertThat(refusal.status()).isEqualTo(413);
          assertThat(refusal.body()).contains(ProblemTypes.FILE_TOO_LARGE, "\"maxBytes\":104857600");
        })
        .expectComplete()
        .verify(LONGEST_CALL);
  }

  // The server learns of a lost connection, and deletes, after the client has seen its own failure.
  private void expectNothingStored() {
    Mono<Set<String>> keysOnceCleared = Mono.fromSupplier(storedObjects::keys)
        .filter(keysBefore::equals)
        .repeatWhenEmpty(attempts -> attempts.delayElements(Duration.ofMillis(100)));

    StepVerifier.create(keysOnceCleared)
        .expectNextCount(1)
        .expectComplete()
        .verify(Duration.ofSeconds(15));
    assertThat(fixtures.rowsOf("blob")).isZero();
  }

  private static ByteBuf zeros(int size) {
    return Unpooled.wrappedBuffer(new byte[size]);
  }

  private record Answer(int status, String body) {

    static Mono<Answer> of(reactor.netty.http.client.HttpClientResponse response, reactor.netty.ByteBufMono body) {
      return body.asString()
          .defaultIfEmpty("")
          .map(text -> new Answer(response.status().code(), Objects.requireNonNull(text)));
    }
  }
}

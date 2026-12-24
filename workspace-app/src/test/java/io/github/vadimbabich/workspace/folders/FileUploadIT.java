package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.fileByAnother;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.DIGEST_MISMATCH;
import static io.github.vadimbabich.workspace.support.ProblemTypes.EMPTY_CONTENT;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_NAME;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.NAME_TAKEN;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PRECONDITION_FAILED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Uploading a new file")
class FileUploadIT {

  private static final byte[] NOTES = "Meeting at noon".getBytes(StandardCharsets.UTF_8);
  private static final Consumer<HttpHeaders> NO_HEADERS = _ -> { };

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  private long projects;
  private Set<String> keysBefore;

  @BeforeEach
  void seedAFolderHoldingAFile() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'taken.txt'), (0, 'Archive'), (0, 'Closed')");
    keysBefore = storedObjects.keys();
  }

  // Whatever the case, the store holds exactly the bytes a row names.
  @AfterEach
  void everyObjectHasARow() {
    Set<String> addedKeys = storedObjects.keys();
    addedKeys.removeAll(keysBefore);

    assertThat((long) addedKeys.size()).isEqualTo(fixtures.rowsOf("blob"));
  }

  @Test
  @DisplayName("an upload is a new file of the caller, described by its bytes and not by the declared type")
  void anUploadIsANewFileOfTheCallerDescribedByItsBytes() {
    Consumer<HttpHeaders> declaredAsAPicture = headers -> headers.setContentType(MediaType.IMAGE_PNG);

    EntityExchangeResult<Item> uploading = upload("notes.txt", NOTES, declaredAsAPicture)
        .expectStatus().isCreated()
        .expectHeader().contentType(MediaType.APPLICATION_JSON)
        .expectBody(Item.class)
        .returnResult();
    Item file = Objects.requireNonNull(uploading.getResponseBody());

    assertThat(file.getKind()).isEqualTo(NodeKind.FILE);
    assertThat(file.getName()).isEqualTo("notes.txt");
    assertThat(file.getParentId()).isEqualTo(wireIdOf(projects));
    assertThat(file.getSizeBytes()).isEqualTo(NOTES.length);
    assertThat(file.getContentType()).isEqualTo("text/plain");
    assertThat(file.getMediaKind()).isEqualTo(MediaKind.TEXT);
    assertThat(file.getCreatedBy().getSubject()).isEqualTo(ALICE);
    assertThat(file.getVersion()).isNotNull();

    String location = Objects.requireNonNull(uploading.getResponseHeaders().getFirst(HttpHeaders.LOCATION));
    String tag = Objects.requireNonNull(uploading.getResponseHeaders().getETag());

    client.mutateWith(alice()).get().uri(location).exchange()
        .expectStatus().isOk()
        .expectHeader().valueEquals(HttpHeaders.ETAG, tag);
  }

  @Test
  void theBytesAndTheirDigestAreStored() {
    upload("notes.txt", NOTES, NO_HEADERS).expectStatus().isCreated();

    String storageKey = textOfTheBlob("storage_key");

    assertThat(storageKey).startsWith(fixtures.companyIdOf(ACME) + "/");
    assertThat(storedObjects.bytesAt(storageKey)).isEqualTo(NOTES);
    assertThat(textOfTheBlob("sha256")).isEqualTo(HexFormat.of().formatHex(sha256Of(NOTES)));
    assertThat(textOfTheBlob("stored_etag")).isNotBlank();
  }

  @Test
  void aMatchingDigestIsAcceptedAndAnotherOneStoresNothing() {
    upload("agreeing.txt", NOTES, headers -> headers.set("Content-Digest", digestOf(NOTES)))
        .expectStatus().isCreated();

    byte[] otherBytes = "Meeting at one".getBytes(StandardCharsets.UTF_8);

    expectProblem(upload("damaged.txt", NOTES, headers -> headers.set("Repr-Digest", digestOf(otherBytes))),
        HttpStatus.BAD_REQUEST, DIGEST_MISMATCH);
    assertThat(filesNamed("damaged.txt")).isZero();
  }

  @Test
  void anUnreadableDigestAndAPartOfAFileAreInvalidRequests() {
    expectProblem(upload("notes.txt", NOTES, headers -> headers.set("Content-Digest", "sha-256=:AAAA:")),
        HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    expectProblem(upload("notes.txt", NOTES, headers -> headers.set(HttpHeaders.CONTENT_RANGE, "bytes 0-14/30")),
        HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    assertThat(filesNamed("notes.txt")).isZero();
  }

  @Test
  void anEmptyBodyIsNoFile() {
    expectProblem(upload("notes.txt", new byte[0], NO_HEADERS), HttpStatus.BAD_REQUEST, EMPTY_CONTENT);
    expectProblem(upload("notes.txt", new byte[0], headers -> headers.setContentLength(0)),
        HttpStatus.BAD_REQUEST, EMPTY_CONTENT);
    assertThat(filesNamed("notes.txt")).isZero();
  }

  @Test
  void aTakenNameIsRefusedAndTheHolderNamed() {
    upload("TAKEN.txt", NOTES, NO_HEADERS)
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(fixtures.idOf(ACME, "taken.txt")));
  }

  @Test
  @DisplayName("a name an item hidden from the caller holds is refused once the bytes are in, without naming it")
  void aNameHeldByAHiddenItemIsRefusedWithoutNamingIt() {
    fixtures.writePolicy(fixtures.idOf(ACME, "taken.txt"), EVERYONE, LEVEL_NONE);

    upload("taken.txt", NOTES, NO_HEADERS)
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").doesNotExist();
  }

  @Test
  void aNameAskedToBeFreeIsAPrecondition() {
    Consumer<HttpHeaders> onlyIfFree = headers -> headers.setIfNoneMatch("*");

    expectProblem(upload("taken.txt", NOTES, onlyIfFree), HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
    upload("free.txt", NOTES, onlyIfFree).expectStatus().isCreated();
    expectProblem(upload("other.txt", NOTES, headers -> headers.setIfNoneMatch("\"1\"")),
        HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  void aNameOutsideTheRulesIsRefused() {
    expectProblem(upload("a/b.txt", NOTES, NO_HEADERS), HttpStatus.BAD_REQUEST, INVALID_NAME);
    expectProblem(client.mutateWith(alice()).post().uri(filesPath(projects)).bodyValue(NOTES).exchange(),
        HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  void whatIsNoFolderTheCallerMayWriteToTakesNoFile() {
    long readable = fixtures.idOf(ACME, "Archive");
    long hidden = fixtures.idOf(ACME, "Closed");
    long file = fixtures.idOf(ACME, "taken.txt");

    expectProblem(uploadInto(file, "notes.txt", NOTES, NO_HEADERS), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);

    fixtures.writePolicy(readable, EVERYONE, LEVEL_READ);
    expectProblem(uploadInto(readable, "notes.txt", NOTES, NO_HEADERS), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    expectProblem(uploadInto(hidden, "notes.txt", NOTES, NO_HEADERS), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("a policy lowered on the folder while the upload waits stores nothing")
  void aPolicyLoweredWhileTheUploadWaitsStoresNothing() {
    String sameNameByAnother = fileByAnother(projects, "notes.txt");

    Mono<HttpStatus> uploadStatus = fixtures.answeredOnceTheOtherRolledBack(
        sameNameByAnother,
        fixtures.policyWritten(projects, EVERYONE, LEVEL_READ),
        () -> statusOf(upload("notes.txt", NOTES, NO_HEADERS)));

    expectAnswer(uploadStatus, HttpStatus.FORBIDDEN);
    assertThat(filesNamed("notes.txt")).isZero();
  }

  @Test
  void anUploadIntoAFolderBeingTrashedStoresNothing() {
    Mono<HttpStatus> uploadStatus = fixtures.answeredOnceTheOtherCommitted(
        trashing(projects), () -> statusOf(upload("notes.txt", NOTES, NO_HEADERS)));

    expectAnswer(uploadStatus, HttpStatus.NOT_FOUND);
    assertThat(filesNamed("notes.txt")).isZero();
  }

  private WebTestClient.ResponseSpec upload(String name, byte[] content, Consumer<HttpHeaders> headers) {
    return uploadInto(projects, name, content, headers);
  }

  private WebTestClient.ResponseSpec uploadInto(
      long folderId, String name, byte[] content, Consumer<HttpHeaders> headers) {
    return client.mutateWith(alice()).post()
        .uri(uri -> uri.path(filesPath(folderId)).queryParam("name", "{name}").build(name))
        .headers(headers)
        .bodyValue(content)
        .exchange();
  }

  private long filesNamed(String name) {
    return fixtures.rowsOf("node where name = '" + name + "'");
  }

  private String textOfTheBlob(String column) {
    String text = fixtures.sql("select " + column + " from blob")
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one()
        .block();

    return Objects.requireNonNull(text);
  }

  private static String digestOf(byte[] content) {
    return "sha-256=:" + Base64.getEncoder().encodeToString(sha256Of(content)) + ":";
  }

  private static byte[] sha256Of(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(content);
    } catch (NoSuchAlgorithmException absence) {
      throw new IllegalStateException(absence);
    }
  }
}

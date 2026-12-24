package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.rowHeldAsAnUpdateHoldsIt;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.versionsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.EMPTY_CONTENT;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PRECONDITION_FAILED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.FileVersion;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Uploading a new version")
class FileContentReplacementIT {

  private static final byte[] PDF = "%PDF-1.7\n%second".getBytes(StandardCharsets.UTF_8);

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  private long file;
  private long folder;
  private long firstVersion;

  @BeforeEach
  void seedAFileWithAVersion() {
    folder = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(folder, "kind_rank, name", "(1, 'report')");
    file = fixtures.idOf(ACME, "report");
    firstVersion = fixtures.writeVersion(file, "acme/report/1", 100, "2026-12-01T10:00:00Z");
  }

  @Test
  void theNewVersionIsTheFilesContentAndTheOldOneStays() {
    EntityExchangeResult<FileVersion> replacing = replace("*")
        .expectStatus().isOk()
        .expectBody(FileVersion.class)
        .returnResult();
    FileVersion added = Objects.requireNonNull(replacing.getResponseBody());

    assertThat(added.getSizeBytes()).isEqualTo(PDF.length);
    assertThat(added.getContentType()).isEqualTo("application/pdf");
    assertThat(added.getAuthor().getSubject()).isEqualTo(ALICE);
    assertThat(replacing.getResponseHeaders().getETag()).isEqualTo("\"" + added.getId() + "\"");

    Item changedFile = bodyAt(client, itemPath(file), alice(), Item.class);

    assertThat(changedFile.getVersion()).isEqualTo(added.getId());
    assertThat(changedFile.getSizeBytes()).isEqualTo(PDF.length);
    assertThat(changedFile.getContentType()).isEqualTo("application/pdf");
    assertThat(changedFile.getMediaKind()).isEqualTo(MediaKind.DOCUMENT);
    assertThat(versionIds()).containsExactly(added.getId(), wireIdOf(firstVersion));
  }

  @Test
  void theCurrentVersionsTagAllowsTheChangeAndAnOlderOneDoesNot() {
    String tagOfTheFirst = tagOf(firstVersion);

    replace(tagOfTheFirst).expectStatus().isOk();

    expectProblem(replace(tagOfTheFirst), HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
    assertThat(versionIds()).hasSize(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"no tag", "\"0\"", "W/\"1\""})
  void aTagThatNamesNoCurrentVersionStoresNothing(String ifMatch) {
    Set<String> keysBefore = storedObjects.keys();

    expectProblem(replace(ifMatch), HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
    assertThat(storedObjects.keys()).isEqualTo(keysBefore);
  }

  @Test
  @DisplayName("a version committed while the upload waits fails its precondition, and its bytes go")
  void aVersionCommittedMeanwhileFailsThePrecondition() {
    Set<String> keysBefore = storedObjects.keys();

    Mono<HttpStatus> status = fixtures.answeredOnceTheOtherCommitted(
        versionByAnother("now()"), () -> statusOf(replace(tagOf(firstVersion))));

    expectAnswer(status, HttpStatus.PRECONDITION_FAILED);
    assertThat(storedObjects.keys()).isEqualTo(keysBefore);
  }

  @Test
  @DisplayName("without a precondition the version recorded last is the newest, also when its transaction began first")
  void theVersionRecordedLastIsTheNewest() {
    Mono<HttpStatus> status = fixtures.answeredOnceTheOtherCommitted(
        versionByAnother("clock_timestamp() + interval '1 second'"), () -> statusOf(replace(null)));

    expectAnswer(status, HttpStatus.OK);

    assertThat(bodyAt(client, itemPath(file), alice(), Item.class).getSizeBytes()).isEqualTo(PDF.length);
    assertThat(versionIds()).hasSize(3);
  }

  @Test
  void aFolderAHiddenFileAndAReadOnlyFileTakeNoVersion() {
    expectProblem(replaceAt(folder, PDF, null), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);

    fixtures.writePolicy(file, EVERYONE, LEVEL_READ);
    expectProblem(replace(null), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    assertThat(versionIds()).hasSize(1);

    fixtures.insertChildren(folder, "kind_rank, name", "(1, 'hidden')");
    long hidden = fixtures.idOf(ACME, "hidden");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    expectProblem(replaceAt(hidden, PDF, null), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  void anEmptyBodyLeavesTheFileAsItWas() {
    expectProblem(replaceAt(file, new byte[0], null), HttpStatus.BAD_REQUEST, EMPTY_CONTENT);
    assertThat(versionIds()).containsExactly(wireIdOf(firstVersion));
  }

  @Test
  void aPolicyLoweredWhileTheUploadWaitsStoresNothing() {
    Mono<HttpStatus> status = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(file), fixtures.policyWritten(file, EVERYONE, LEVEL_READ),
        () -> statusOf(replace(null)));

    expectAnswer(status, HttpStatus.FORBIDDEN);
    assertThat(versionIds()).hasSize(1);
  }

  @Test
  void aFileBeingTrashedTakesNoVersion() {
    Mono<HttpStatus> status = fixtures.answeredOnceTheOtherCommitted(trashing(file), () -> statusOf(replace(null)));

    expectAnswer(status, HttpStatus.NOT_FOUND);
    assertThat(fixtures.rowsOf("version")).isOne();
  }

  private WebTestClient.ResponseSpec replace(String ifMatch) {
    return replaceAt(file, PDF, ifMatch);
  }

  private WebTestClient.ResponseSpec replaceAt(long fileId, byte[] content, String ifMatch) {
    WebTestClient.RequestBodySpec request = client.mutateWith(alice()).put().uri(contentPath(fileId));

    if (ifMatch != null) {
      request.header(HttpHeaders.IF_MATCH, ifMatch);
    }

    return request.bodyValue(content).exchange();
  }

  private String versionByAnother(String createdAt) {
    return """
        with stored as (
          insert into blob (company_id, storage_key) values (1, 'acme/report/another') returning company_id, blob_id),
        held as (select node_id from node where node_id = %d for no key update)
        insert into version (company_id, node_id, blob_id, size_bytes, author, created_at)
        select stored.company_id, held.node_id, stored.blob_id, 7, 'seed', %s from stored, held
        """.formatted(file, createdAt);
  }

  private List<String> versionIds() {
    return bodyAt(client, versionsPath(file), alice(), VersionPage.class).getItems().stream()
        .map(FileVersion::getId)
        .toList();
  }

  private static String tagOf(long versionId) {
    return "\"" + wireIdOf(versionId) + "\"";
  }
}

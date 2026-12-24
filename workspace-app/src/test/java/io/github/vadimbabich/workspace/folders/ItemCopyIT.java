package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_DELETE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_LIST;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.fileByAnother;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.versionsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.COPY_OF_A_FOLDER;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_NAME;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.NAME_TAKEN;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Capabilities;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Copying a file")
class ItemCopyIT {

  private static final long SIZE_OF_THE_CURRENT_VERSION = 2_048;
  private static final String OF_THE_LIVE_ITEMS_NAMED = " from node where name = :name and deleted_at is null";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long archive;

  // The company's default policy gives everyone delete.
  @BeforeEach
  void seedAFolderHoldingAFileWithTwoVersionsAndAFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name, media_kind, content_type, user_metadata", """
        (1, 'report.pdf', 2, 'application/pdf', '{"project": "apollo"}'), (0, 'Archive', 0, null, '{}')
        """);
    report = fixtures.idOf(ACME, "report.pdf");
    archive = fixtures.idOf(ACME, "Archive");

    fixtures.writeVersion(report, "blob-of-the-first-version", 1_024, "2026-01-01T10:00:00Z");
    fixtures.writeVersion(report, "blob-of-the-current-version", SIZE_OF_THE_CURRENT_VERSION, "2026-02-01T10:00:00Z");
  }

  @Test
  @DisplayName("a copy is a new file in the folder named, created and owned by the caller, described as its source")
  void aCopyIsANewFileOfTheCallerDescribedAsItsSource() {
    Item copy = copiedInto(archive);

    assertThat(copy.getId()).isNotEqualTo(wireIdOf(report));
    assertThat(copy.getKind()).isEqualTo(NodeKind.FILE);
    assertThat(copy.getName()).isEqualTo("report.pdf");
    assertThat(copy.getParentId()).isEqualTo(wireIdOf(archive));
    assertThat(copy.getSizeBytes()).isEqualTo(SIZE_OF_THE_CURRENT_VERSION);
    assertThat(copy.getMediaKind()).isEqualTo(MediaKind.DOCUMENT);
    assertThat(copy.getContentType()).isEqualTo("application/pdf");
    assertThat(copy.getCreatedBy().getSubject()).isEqualTo(ALICE);
    assertThat(copy.getModifiedBy().getSubject()).isEqualTo(ALICE);
    assertThat(copy.getModifiedAt()).isEqualTo(copy.getCreatedAt());
    assertThat(textOfTheCopy("owner", copy)).isEqualTo(ALICE);
    assertThat(textOfTheCopy("user_metadata ->> 'project'", copy)).isEqualTo("apollo");
    assertThat(namesWalking(client, childrenPath(archive), alice())).containsExactly("report.pdf");
  }

  @Test
  @DisplayName("the answer names where the copy is read and carries the tag that read answers")
  void theAnswerNamesWhereTheCopyIsReadAndCarriesItsTag() {
    EntityExchangeResult<Item> copying = copyOf(report, alice(), Map.of("parentId", wireIdOf(archive)))
        .expectStatus().isCreated()
        .expectHeader().contentType(MediaType.APPLICATION_JSON)
        .expectBody(Item.class)
        .returnResult();
    String location = copying.getResponseHeaders().getFirst(HttpHeaders.LOCATION);
    String copyTag = copying.getResponseHeaders().getETag();
    Item copy = Objects.requireNonNull(copying.getResponseBody());

    assertThat(location).isEqualTo("/api/v1/items/" + copy.getId());
    assertThat(copyTag).isNotNull();

    client.mutateWith(alice()).get().uri(Objects.requireNonNull(location)).exchange()
        .expectStatus().isOk()
        .expectHeader().valueEquals(HttpHeaders.ETAG, copyTag);
  }

  @Test
  @DisplayName("the copy has one version, by the caller, of the source's current content; the source keeps its two")
  void theCopyHasOneVersionOfTheSourcesCurrentContent() {
    Item copy = copiedInto(archive);

    VersionPage versionsOfTheCopy = bodyAt(client, versionsPath(storedIdOf(copy)), alice(), VersionPage.class);

    assertThat(versionsOfTheCopy.getTotalCount()).isEqualTo(1);
    assertThat(versionsOfTheCopy.getItems().getFirst().getSizeBytes()).isEqualTo(SIZE_OF_THE_CURRENT_VERSION);
    assertThat(versionsOfTheCopy.getItems().getFirst().getAuthor().getSubject()).isEqualTo(ALICE);
    assertThat(storageKeysOf(storedIdOf(copy))).containsExactly("blob-of-the-current-version");
    assertThat(fixtures.rowsOf("version where node_id = " + report)).isEqualTo(2);
    assertThat(fixtures.rowsOf("blob")).isEqualTo(2);
  }

  @Test
  @DisplayName("a file without a version is copied without one")
  void aFileWithoutAVersionIsCopiedWithoutOne() {
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'empty.txt')");

    Item copy = copied(fixtures.idOf(ACME, "empty.txt"), Map.of("parentId", wireIdOf(archive)));

    assertThat(copy.getSizeBytes()).isZero();
    assertThat(fixtures.rowsOf("version where node_id = " + storedIdOf(copy))).isZero();
  }

  @Test
  @DisplayName("a name sent names the copy, so the source's own folder takes it")
  void aNameSentNamesTheCopy() {
    Item copy = copied(report, Map.of("parentId", wireIdOf(projects), "name", "report (copy).pdf"));

    assertThat(copy.getName()).isEqualTo("report (copy).pdf");
    assertThat(namesWalking(client, childrenPath(projects), alice()))
        .containsExactly("Archive", "report (copy).pdf", "report.pdf");
  }

  @Test
  @DisplayName("a live item of the resulting name in the folder refuses the copy and is named")
  void aLiveItemOfTheResultingNameRefusesTheCopyAndIsNamed() {
    copyOf(report, alice(), Map.of("parentId", wireIdOf(projects)))
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(report));

    assertThat(liveItemsNamed("report.pdf")).isEqualTo(1);
  }

  @Test
  @DisplayName("a copy takes none of the source's policies: its folder decides, and its owner alone sets its own")
  void aCopyTakesNoneOfTheSourcesPolicies() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_READ);
    fixtures.writePolicy(report, attributesOf(HEIDI), LEVEL_DELETE);
    fixtures.writePolicy(archive, EVERYONE, LEVEL_WRITE);

    Item copy = copied(report, heidi(), Map.of("parentId", wireIdOf(archive)));

    assertThat(fixtures.rowsOf("acl.access_policy where node_id = " + storedIdOf(copy))).isZero();
    assertThat(copy.getCapabilities().getWrite()).isTrue();
    assertThat(copy.getCapabilities().getDelete()).isFalse();
    assertThat(copy.getCapabilities().getAssign()).isTrue();
    assertThat(capabilitiesOfTheCopyFor(alice(), copy).getWrite()).isTrue();
    assertThat(capabilitiesOfTheCopyFor(alice(), copy).getAssign()).isFalse();
  }

  @Test
  @DisplayName("a file the caller may see but not read is not copied")
  void aFileTheCallerMayNotReadIsNotCopied() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_LIST);

    expectProblem(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive))),
        HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(liveItemsNamed("report.pdf")).isEqualTo(1);
  }

  @Test
  @DisplayName("a folder the caller may see but not write to takes no copy")
  void aFolderTheCallerMayNotWriteToTakesNoCopy() {
    fixtures.writePolicy(archive, EVERYONE, LEVEL_READ);

    expectProblem(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive))),
        HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(liveItemsNamed("report.pdf")).isEqualTo(1);
  }

  @Test
  @DisplayName("a hidden file, a trashed one, the root and an absent id answer alike, and nothing is copied")
  void whatIsNoItemTheCallerSeesAnswersLikeAnAbsentId() {
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'hidden.txt'), (1, 'binned.txt')");
    long hidden = fixtures.idOf(ACME, "hidden.txt");
    long binned = fixtures.idOf(ACME, "binned.txt");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.trash(binned);

    for (long sourceId : List.of(hidden, binned, fixtures.rootOf(ACME), 999_999L)) {
      copyOf(sourceId, alice(), Map.of("parentId", wireIdOf(archive)))
          .expectStatus().isNotFound()
          .expectBody()
          .jsonPath("$.type").isEqualTo(ITEM_NOT_FOUND)
          .jsonPath("$.errors").doesNotExist();
    }

    assertThat(fixtures.rowsOf("node where parent_id = " + archive)).isZero();
  }

  @Test
  @DisplayName("a folder named that is hidden, trashed, a file, the root or absent is not found and pointed at")
  void aFolderNamedThatTheCallerDoesNotSeeIsNotFoundAndPointedAt() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Hidden'), (0, 'Binned'), (1, 'notes.txt')");
    long hidden = fixtures.idOf(ACME, "Hidden");
    long binned = fixtures.idOf(ACME, "Binned");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.trash(binned);
    List<Long> notAFolderAliceSees = List.of(
        hidden, binned, fixtures.idOf(ACME, "notes.txt"), fixtures.rootOf(ACME), 999_999L);

    for (long folderId : notAFolderAliceSees) {
      copyOf(report, alice(), Map.of("parentId", wireIdOf(folderId), "name", "copy.pdf"))
          .expectStatus().isNotFound()
          .expectBody()
          .jsonPath("$.type").isEqualTo(ITEM_NOT_FOUND)
          .jsonPath("$.errors[0].pointer").isEqualTo("/parentId");
    }

    assertThat(liveItemsNamed("copy.pdf")).isZero();
  }

  @Test
  @DisplayName("a folder is not copied, and the answer says so")
  void aFolderIsNotCopied() {
    expectProblem(copyOf(archive, alice(), Map.of("parentId", wireIdOf(projects), "name", "Archive 2")),
        HttpStatus.UNPROCESSABLE_CONTENT, COPY_OF_A_FOLDER);

    assertThat(liveItemsNamed("Archive 2")).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{}",
      "{\"name\": \"copy.pdf\"}",
      "{\"parentId\": null}",
      "{\"parentId\": \"not an id\"}",
      "{\"parentId\": \"%s\", \"name\": null}",
      "{\"parentId\": \"%s\", \"name\": \"\"}",
      "{\"parentId\": \"%s\", \"owner\": \"sub-heidi\"}"})
  @DisplayName("a body without the folder, with a null or empty name, or with a member off its schema is refused")
  void aBodyOffItsSchemaIsRefused(String bodyPattern) {
    String body = bodyPattern.formatted(wireIdOf(archive));

    expectProblem(copyOf(report, alice(), body), HttpStatus.BAD_REQUEST, INVALID_REQUEST);

    assertThat(fixtures.rowsOf("node where parent_id = " + archive)).isZero();
  }

  @Test
  @DisplayName("a name that breaks a rule beyond the schema is an invalid name")
  void aNameThatBreaksARuleBeyondTheSchemaIsAnInvalidName() {
    expectProblem(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive), "name", "a/b.pdf")),
        HttpStatus.BAD_REQUEST, INVALID_NAME);
  }

  @Test
  @DisplayName("a policy lowered on the folder while the copy waits for another's uncommitted file of that name copies nothing")
  void aPolicyLoweredWhileTheCopyWaitsCopiesNothing() {
    String sameNameByAnother = fileByAnother(archive, "report.pdf");

    Mono<HttpStatus> copyStatus = fixtures.answeredOnceTheOtherRolledBack(
        sameNameByAnother,
        fixtures.policyWritten(archive, EVERYONE, LEVEL_READ),
        () -> statusOf(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive)))));

    expectAnswer(copyStatus, HttpStatus.FORBIDDEN);
    assertThat(fixtures.rowsOf("node where parent_id = " + archive)).isZero();
  }

  @Test
  @DisplayName("a policy lowered on the file while its copy waits copies nothing: the caller may no longer read it")
  void aPolicyLoweredOnTheFileWhileItsCopyWaitsCopiesNothing() {
    String sameNameByAnother = fileByAnother(archive, "report.pdf");

    Mono<HttpStatus> copyStatus = fixtures.answeredOnceTheOtherRolledBack(
        sameNameByAnother,
        fixtures.policyWritten(report, EVERYONE, LEVEL_LIST),
        () -> statusOf(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive)))));

    expectAnswer(copyStatus, HttpStatus.FORBIDDEN);
    assertThat(fixtures.rowsOf("node where parent_id = " + archive)).isZero();
  }

  @Test
  @DisplayName("a copy into a folder another transaction is trashing waits for it, and copies nothing into the trash")
  void aCopyIntoAFolderBeingTrashedCopiesNothing() {
    Mono<HttpStatus> copyStatus = fixtures.answeredOnceTheOtherCommitted(
        trashing(archive), () -> statusOf(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive)))));

    expectAnswer(copyStatus, HttpStatus.NOT_FOUND);
    assertThat(fixtures.rowsOf("node where parent_id = " + archive)).isZero();
  }

  @Test
  @DisplayName("a source purged for good, with its bytes, while its copy is made is not found")
  void aSourcePurgedWithItsBytesMeanwhileIsNotFound() {
    String purgedWithItsBytes = "delete from version where node_id = %d; delete from blob".formatted(report);

    Mono<HttpStatus> copyStatus = fixtures.answeredOnceTheOtherCommitted(
        purgedWithItsBytes,
        () -> statusOf(copyOf(report, alice(), Map.of("parentId", wireIdOf(archive)))));

    expectAnswer(copyStatus, HttpStatus.NOT_FOUND);
    assertThat(fixtures.rowsOf("node where parent_id = " + archive)).isZero();
  }

  private Item copiedInto(long folderId) {
    return copied(report, Map.of("parentId", wireIdOf(folderId)));
  }

  private Item copied(long sourceId, Map<String, String> newCopy) {
    return copied(sourceId, alice(), newCopy);
  }

  private Item copied(long sourceId, JwtMutator caller, Map<String, String> newCopy) {
    Item copy = copyOf(sourceId, caller, newCopy)
        .expectStatus().isCreated()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(copy);
  }

  private WebTestClient.ResponseSpec copyOf(long sourceId, JwtMutator caller, Object newCopy) {
    return client.mutateWith(caller).post().uri(copiesPath(sourceId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(newCopy)
        .exchange();
  }

  private Capabilities capabilitiesOfTheCopyFor(JwtMutator caller, Item copy) {
    return bodyAt(client, itemPath(storedIdOf(copy)), caller, Item.class).getCapabilities();
  }

  private static long storedIdOf(Item copy) {
    return WireIdentifiers.storedIdOf(copy.getId());
  }

  private String textOfTheCopy(String expression, Item copy) {
    String text = fixtures.sql("select " + expression + " from node where node_id = " + storedIdOf(copy))
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one()
        .block();

    return Objects.requireNonNull(text);
  }

  private List<String> storageKeysOf(long fileId) {
    List<String> storageKeys = fixtures.sql("""
            select blob.storage_key from version join blob using (company_id, blob_id) where version.node_id = %d
            """.formatted(fileId))
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList()
        .block();

    return Objects.requireNonNull(storageKeys);
  }

  private long liveItemsNamed(String itemName) {
    return fixtures.longSelectedBy("select count(*)" + OF_THE_LIVE_ITEMS_NAMED, Map.of("name", itemName));
  }
}

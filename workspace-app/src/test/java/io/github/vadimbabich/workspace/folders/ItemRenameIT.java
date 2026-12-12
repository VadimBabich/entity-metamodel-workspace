package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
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
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.time.Duration;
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
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Renaming an item")
class ItemRenameIT {

  private static final MediaType MERGE_PATCH = MediaType.valueOf("application/merge-patch+json");
  private static final String A_TAG_OF_NO_ITEM = "\"0000000000000000000000\"";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long archive;

  @BeforeEach
  void seedAFolderWithAFileAFolderAndATrashedFile() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Archive'), (1, 'binned.txt')");
    fixtures.run("update node set deleted_at = now() where name = 'binned.txt'");

    report = fixtures.idOf(ACME, "report.pdf");
    archive = fixtures.idOf(ACME, "Archive");
  }

  @Test
  @DisplayName("a renamed file keeps its id and creator, and its last modification is the rename, by the caller")
  void aRenamedFileWasLastModifiedByTheCaller() {
    Item renamed = renamedTo(report, "summary.pdf");

    assertThat(renamed.getId()).isEqualTo(wireIdOf(report));
    assertThat(renamed.getName()).isEqualTo("summary.pdf");
    assertThat(renamed.getCreatedBy().getSubject()).isEqualTo("seed");
    assertThat(renamed.getModifiedBy().getSubject()).isEqualTo(ALICE);
    assertThat(renamed.getModifiedAt()).isAfter(renamed.getCreatedAt());
    assertThat(namesWalking(client, childrenPath(projects), alice())).containsExactly("Archive", "summary.pdf");
  }

  @Test
  void aFolderIsRenamedAsAFileIs() {
    Item renamed = renamedTo(archive, "Old");

    assertThat(renamed.getName()).isEqualTo("Old");
    assertThat(namesWalking(client, childrenPath(projects), alice())).containsExactly("Old", "report.pdf");
  }

  @Test
  @DisplayName("the answer carries the tag a read of the renamed item answers, which is not the one before")
  void theAnswerCarriesTheRenamedItemsTag() {
    String tagBefore = currentTagOf(report);

    EntityExchangeResult<Item> rename = renameOf(report, "summary.pdf")
        .expectStatus().isOk()
        .expectHeader().contentType(MediaType.APPLICATION_JSON)
        .expectBody(Item.class)
        .returnResult();
    String renamedTag = rename.getResponseHeaders().getETag();

    assertThat(renamedTag).isNotNull().isNotEqualTo(tagBefore).isEqualTo(currentTagOf(report));
  }

  @Test
  @DisplayName("an item the caller may see but not write to keeps its name")
  void anItemTheCallerMayNotWriteToKeepsItsName() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_READ);

    expectProblem(renameOf(report, "summary.pdf"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("a hidden item, a trashed one, the root and an absent id answer alike, and nothing is renamed")
  void whatTheCallerMayNotSeeAnswersLikeAnAbsentId() {
    long binned = fixtures.idOf(ACME, "binned.txt");
    long root = fixtures.rootOf(ACME);
    fixtures.writePolicy(archive, EVERYONE, LEVEL_NONE);

    for (long unseen : List.of(archive, binned, root, 999_999L)) {
      expectProblem(renameOf(unseen, "renamed"), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }

    assertThat(nameOf(archive)).isEqualTo("Archive");
    assertThat(nameOf(binned)).isEqualTo("binned.txt");
    assertThat(nameOf(root)).isEmpty();
  }

  @Test
  @DisplayName("another live item of that name in the folder refuses the rename and is named")
  void aSiblingOfThatNameRefusesTheRenameAndIsNamed() {
    renameOf(report, "Archive")
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(archive));

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  void anItemTakesTheNameOfATrashedSibling() {
    assertThat(renamedTo(report, "binned.txt").getName()).isEqualTo("binned.txt");
  }

  @Test
  @DisplayName("an item changes the case of its own name, and takes no sibling's name in another case")
  void anItemChangesTheCaseOfItsOwnNameOnly() {
    assertThat(renamedTo(report, "Report.PDF").getName()).isEqualTo("Report.PDF");

    renameOf(report, "ARCHIVE")
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(archive));

    assertThat(nameOf(report)).isEqualTo("Report.PDF");
  }

  @Test
  void anItemRenamedToItsOwnNameIsNotRefused() {
    assertThat(renamedTo(report, "report.pdf").getName()).isEqualTo("report.pdf");
  }

  @Test
  void aNameThatBreaksARuleBeyondTheSchemaIsAnInvalidName() {
    expectProblem(renameOf(report, "a/b"), HttpStatus.BAD_REQUEST, INVALID_NAME);

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"name\": \"\"}", "{\"name\": null}", "{\"parentId\": \"7\"}"})
  void aPatchWithoutANameInItsBoundsIsAnInvalidRequest(String patch) {
    WebTestClient.ResponseSpec refusal = client.mutateWith(alice()).patch().uri(itemPath(report))
        .contentType(MERGE_PATCH)
        .bodyValue(patch)
        .exchange();

    expectProblem(refusal, HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  @DisplayName("a member the patch's schema does not name is refused and pointed at, and nothing is renamed")
  void aMemberThePatchDoesNotDefineIsRefusedAndPointedAt() {
    client.mutateWith(alice()).patch().uri(itemPath(report))
        .contentType(MERGE_PATCH)
        .bodyValue("{\"name\": \"summary.pdf\", \"parentId\": \"7\"}")
        .exchange()
        .expectStatus().isBadRequest()
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(INVALID_REQUEST)
        .jsonPath("$.errors.length()").isEqualTo(1)
        .jsonPath("$.errors[0].pointer").isEqualTo("/parentId");

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("half a surrogate pair is refused: the database would store a name the caller did not send")
  void aNameHoldingHalfASurrogatePairIsAnInvalidName() {
    WebTestClient.ResponseSpec refusal = client.mutateWith(alice()).patch().uri(itemPath(report))
        .contentType(MERGE_PATCH)
        .bodyValue("{\"name\": \"report\\ud800.pdf\"}")
        .exchange();

    expectProblem(refusal, HttpStatus.BAD_REQUEST, INVALID_NAME);
    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("a patch in another media type is refused, and the answer names the accepted one")
  void aPatchInAnotherMediaTypeIsRefusedNamingTheAcceptedOne() {
    client.mutateWith(alice()).patch().uri(itemPath(report))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("name", "summary.pdf"))
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectHeader().valueEquals("Accept-Patch", MERGE_PATCH.toString());

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("If-Match naming the item's current tag, of either view, among others or as an asterisk, renames")
  void ifMatchNamingTheCurrentTagRenames() {
    conditionalRenameOf(report, "one.pdf", currentTagOf(report)).expectStatus().isOk();
    conditionalRenameOf(report, "two.pdf", basicTagOf(report)).expectStatus().isOk();
    conditionalRenameOf(report, "three.pdf", A_TAG_OF_NO_ITEM + ", " + currentTagOf(report)).expectStatus().isOk();
    conditionalRenameOf(report, "four.pdf", "*").expectStatus().isOk();

    assertThat(nameOf(report)).isEqualTo("four.pdf");
  }

  @Test
  @DisplayName("If-Match naming a tag the item no longer has changes nothing: a rename the caller has not seen came first")
  void ifMatchNamingAStaleTagChangesNothing() {
    String tagTheCallerRead = currentTagOf(report);
    renamedTo(report, "renamed-by-another.pdf");

    conditionalRenameOf(report, "summary.pdf", tagTheCallerRead)
        .expectStatus().isEqualTo(HttpStatus.PRECONDITION_FAILED)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(PRECONDITION_FAILED)
        .jsonPath("$.title").isEqualTo("Precondition failed");

    assertThat(nameOf(report)).isEqualTo("renamed-by-another.pdf");
  }

  @ParameterizedTest
  @ValueSource(strings = {"W/%s", "not-a-tag", "\"\""})
  @DisplayName("If-Match compares strongly: the current tag as a weak one, and a value that is no tag, match nothing")
  void ifMatchThatNamesNoStrongCurrentTagChangesNothing(String ifMatchPattern) {
    String ifMatch = ifMatchPattern.formatted(currentTagOf(report));

    expectProblem(conditionalRenameOf(report, "summary.pdf", ifMatch),
        HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("a caller who may not write is told so whatever If-Match says: the precondition is not looked at")
  void aRefusalComesBeforeThePrecondition() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_READ);

    expectProblem(conditionalRenameOf(report, "summary.pdf", A_TAG_OF_NO_ITEM),
        HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  @DisplayName("a policy lowered while the rename waits for the row leaves the name unchanged")
  void aPolicyLoweredWhileTheRenameWaitsLeavesTheNameUnchanged() {
    // The lock an update of the row takes. A stronger one would also hold back the policy's foreign-key check.
    String rowHeldAsAnUpdateHoldsIt = "select 1 from node where node_id = %d for no key update".formatted(report);
    Mono<HttpStatus> renameStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt,
        fixtures.policyWritten(report, EVERYONE, LEVEL_READ),
        () -> statusOf(renameOf(report, "summary.pdf")));

    StepVerifier.create(renameStatus)
        .expectNext(HttpStatus.FORBIDDEN)
        .expectComplete()
        .verify(Duration.ofSeconds(30));

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("an item trashed while its rename waits for the row is no longer found, and keeps its name")
  void anItemTrashedWhileItsRenameWaitsIsNoLongerFound() {
    String trashed = "update node set deleted_at = now() where node_id = " + report;
    WebTestClient.RequestHeadersSpec<?> rename = renameRequest(report, "summary.pdf");
    Mono<HttpStatus> renameStatus = fixtures.answeredOnceTheOtherCommitted(
        trashed, () -> statusOf(rename.exchange()));

    StepVerifier.create(renameStatus)
        .expectNext(HttpStatus.NOT_FOUND)
        .expectComplete()
        .verify(Duration.ofSeconds(30));

    assertThat(nameOf(report)).isEqualTo("report.pdf");
  }

  @Test
  @DisplayName("an item changed while its conditional rename waits for the row fails the precondition")
  void anItemChangedWhileItsConditionalRenameWaitsFailsThePrecondition() {
    String renamedByAnother = "update node set name = 'theirs.pdf' where node_id = " + report;
    WebTestClient.RequestHeadersSpec<?> conditionalRename = renameRequest(report, "mine.pdf")
        .header(HttpHeaders.IF_MATCH, currentTagOf(report));
    Mono<HttpStatus> renameStatus = fixtures.answeredOnceTheOtherCommitted(
        renamedByAnother, () -> statusOf(conditionalRename.exchange()));

    StepVerifier.create(renameStatus)
        .expectNext(HttpStatus.PRECONDITION_FAILED)
        .expectComplete()
        .verify(Duration.ofSeconds(30));

    assertThat(nameOf(report)).isEqualTo("theirs.pdf");
  }

  @Test
  @DisplayName("If-Match: * asks only that the item exists: a change by another while the rename waits does not fail it")
  void ifMatchAnyItemRenamesWhateverChangedMeanwhile() {
    String renamedByAnother = "update node set name = 'theirs.pdf' where node_id = " + report;
    WebTestClient.RequestHeadersSpec<?> renameOfAnyState = renameRequest(report, "mine.pdf")
        .header(HttpHeaders.IF_MATCH, "*");
    Mono<HttpStatus> renameStatus = fixtures.answeredOnceTheOtherCommitted(
        renamedByAnother, () -> statusOf(renameOfAnyState.exchange()));

    StepVerifier.create(renameStatus)
        .expectNext(HttpStatus.OK)
        .expectComplete()
        .verify(Duration.ofSeconds(30));

    assertThat(nameOf(report)).isEqualTo("mine.pdf");
  }

  @Test
  @DisplayName("the database judges which characters exist: an unassigned one is refused, a newly assigned one kept")
  void theDatabaseJudgesWhichCharactersExist() {
    expectProblem(renameOf(report, "unassigned\u0378.pdf"), HttpStatus.BAD_REQUEST, INVALID_NAME);
    assertThat(nameOf(report)).isEqualTo("report.pdf");

    String assignedInUnicode17 = "beria \ud81b\udea0.pdf";
    assertThat(renamedTo(report, assignedInUnicode17).getName()).isEqualTo(assignedInUnicode17);
  }

  private WebTestClient.RequestHeadersSpec<?> renameRequest(long itemId, String name) {
    return client.mutateWith(alice()).patch().uri(itemPath(itemId))
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("name", name));
  }

  private Item renamedTo(long itemId, String name) {
    Item renamed = renameOf(itemId, name)
        .expectStatus().isOk()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(renamed);
  }

  private WebTestClient.ResponseSpec renameOf(long itemId, String name) {
    return renameRequest(itemId, name).exchange();
  }

  private WebTestClient.ResponseSpec conditionalRenameOf(long itemId, String name, String ifMatch) {
    return renameRequest(itemId, name)
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .exchange();
  }

  private String currentTagOf(long itemId) {
    return tagAt(itemPath(itemId));
  }

  private String basicTagOf(long itemId) {
    return tagAt(itemPath(itemId) + "?view=BASIC");
  }

  private String tagAt(String itemPathAndQuery) {
    String tag = client.mutateWith(alice()).get().uri(itemPathAndQuery).exchange()
        .expectStatus().isOk()
        .returnResult(Void.class)
        .getResponseHeaders().getETag();

    return Objects.requireNonNull(tag);
  }

  private String nameOf(long itemId) {
    String storedName = fixtures.sql("select name from node where node_id = " + itemId)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one()
        .block();

    return Objects.requireNonNull(storedName);
  }
}

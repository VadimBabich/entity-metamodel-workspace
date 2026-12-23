package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.rowHeldAsAnUpdateHoldsIt;
import static io.github.vadimbabich.workspace.support.ListingRequests.A_TAG_OF_NO_ITEM;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.currentTagOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.FOLDER_NOT_EMPTY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PRECONDITION_FAILED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Moving an item to the trash")
class ItemTrashIT {

  private static final String WITH_ITS_CONTENT = "?force=true";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long archive;
  private long deep;
  private long deepest;
  private long empty;

  @BeforeEach
  void seedAFolderHoldingAFileAnEmptyFolderAndAFolderTwoLevelsDeep() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Archive'), (0, 'Empty')");
    report = fixtures.idOf(ACME, "report.pdf");
    archive = fixtures.idOf(ACME, "Archive");
    empty = fixtures.idOf(ACME, "Empty");

    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'old.txt'), (0, 'Deep')");
    deep = fixtures.idOf(ACME, "Deep");
    fixtures.insertChildren(deep, "kind_rank, name", "(1, 'deepest.txt')");
    deepest = fixtures.idOf(ACME, "deepest.txt");
  }

  @Test
  @DisplayName("a trashed file leaves its folder's listing and keeps its row, its name and its last modifier")
  void aTrashedFileLeavesTheListingAndKeepsItsRow() {
    trashOf(report)
        .expectStatus().isNoContent()
        .expectBody().isEmpty();

    assertThat(namesWalking(client, childrenPath(projects), alice())).containsExactly("Archive", "Empty");
    assertThat(fixtures.isTrashed(report)).isTrue();
    assertThat(storedText("select name || ', last modified by ' || modified_by from node where node_id = " + report))
        .isEqualTo("report.pdf, last modified by seed");
    expectProblem(client, itemPath(report), alice(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  void anEmptyFolderIsTrashedAsAFileIs() {
    trashOf(empty).expectStatus().isNoContent();

    assertThat(fixtures.isTrashed(empty)).isTrue();
  }

  @Test
  @DisplayName("a folder holding a live item is refused without force, and nothing is trashed")
  void aFolderHoldingALiveItemIsRefusedWithoutForce() {
    expectProblem(trashOf(archive), HttpStatus.CONFLICT, FOLDER_NOT_EMPTY);

    assertThat(fixtures.isTrashed(archive)).isFalse();
  }

  @Test
  @DisplayName("with force a folder is trashed with its content: nothing below is marked, and none of it is found")
  void withForceAFolderTakesItsContentAlongUnmarked() {
    forcedTrashOf(archive).expectStatus().isNoContent();

    assertThat(fixtures.isTrashed(archive)).isTrue();
    assertThat(fixtures.isTrashed(deep)).isFalse();
    assertThat(fixtures.isTrashed(deepest)).isFalse();
    expectProblem(client, itemPath(deepest), alice(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("a folder whose only items are in the trash already is empty: it needs no force")
  void aFolderHoldingOnlyTrashedItemsNeedsNoForce() {
    fixtures.trash(deepest);

    trashOf(deep).expectStatus().isNoContent();

    assertThat(fixtures.isTrashed(deep)).isTrue();
  }

  @Test
  @DisplayName("one item, at any depth, the caller may not delete refuses the folder's removal, and nothing is trashed")
  void oneItemInsideTheCallerMayNotDeleteRefusesTheFolder() {
    fixtures.writePolicy(deepest, EVERYONE, LEVEL_WRITE);

    expectProblem(forcedTrashOf(archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.isTrashed(archive)).isFalse();
  }

  @Test
  @DisplayName("a subfolder hidden from the caller refuses the folder's removal as an item they may not delete does")
  void aHiddenSubfolderRefusesTheFolder() {
    fixtures.writePolicy(deep, EVERYONE, LEVEL_NONE);

    expectProblem(forcedTrashOf(archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.isTrashed(archive)).isFalse();
  }

  @Test
  @DisplayName("what is in the trash already, and what lies below it, does not count toward what the caller must hold")
  void whatIsTrashedAlreadyAndWhatLiesBelowItDoesNotCount() {
    fixtures.writePolicy(deepest, EVERYONE, LEVEL_READ);
    fixtures.writePolicy(deep, EVERYONE, LEVEL_READ);
    fixtures.trash(deep);

    forcedTrashOf(archive).expectStatus().isNoContent();

    assertThat(fixtures.isTrashed(archive)).isTrue();
  }

  @Test
  @DisplayName("an item the caller may write to but not delete stays where it is")
  void anItemTheCallerMayNotDeleteStays() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_WRITE);

    expectProblem(trashOf(report), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.isTrashed(report)).isFalse();
  }

  @Test
  @DisplayName("a hidden item, a trashed one, the root and an absent id answer alike, and nothing is trashed")
  void whatTheCallerMayNotSeeAnswersLikeAnAbsentId() {
    long root = fixtures.rootOf(ACME);
    fixtures.writePolicy(empty, EVERYONE, LEVEL_NONE);
    fixtures.run("update node set deleted_at = timestamptz '2026-01-01T00:00:00Z' where node_id = " + report);

    for (long unseen : List.of(empty, report, root, 999_999L)) {
      expectProblem(forcedTrashOf(unseen), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }

    assertThat(fixtures.isTrashed(empty)).isFalse();
    assertThat(fixtures.isTrashed(root)).isFalse();
    assertThat(storedText("select deleted_at::date::text from node where node_id = " + report))
        .isEqualTo("2026-01-01");
  }

  @Test
  void aTopLevelFolderIsTrashedAsAnyOther() {
    forcedTrashOf(projects).expectStatus().isNoContent();

    assertThat(fixtures.isTrashed(projects)).isTrue();
  }

  @Test
  @DisplayName("If-Match naming the item's current tag trashes it; a tag it no longer has changes nothing")
  void ifMatchTrashesOnlyTheItemTheCallerRead() {
    String tagTheCallerRead = currentTagOf(client, report, alice());

    expectProblem(conditionalTrashOf(report, A_TAG_OF_NO_ITEM), HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
    assertThat(fixtures.isTrashed(report)).isFalse();

    conditionalTrashOf(report, tagTheCallerRead).expectStatus().isNoContent();
    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  @Test
  @DisplayName("an item changed while its conditional trash waits for the row fails the precondition and stays")
  void anItemChangedWhileItsConditionalTrashWaitsStays() {
    String renamedByAnother = "update node set name = 'theirs.pdf' where node_id = " + report;
    WebTestClient.RequestHeadersSpec<?> conditionalTrash = trashRequest(report, "")
        .header(HttpHeaders.IF_MATCH, currentTagOf(client, report, alice()));
    Mono<HttpStatus> trashStatus = fixtures.answeredOnceTheOtherCommitted(
        renamedByAnother, () -> statusOf(conditionalTrash.exchange()));

    expectAnswer(trashStatus, HttpStatus.PRECONDITION_FAILED);

    assertThat(fixtures.isTrashed(report)).isFalse();
  }

  @Test
  @DisplayName("a policy lowered on the item while its trash waits for the row leaves it live")
  void aPolicyLoweredOnTheItemWhileItsTrashWaitsLeavesItLive() {
    Mono<HttpStatus> trashStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(report),
        fixtures.policyWritten(report, EVERYONE, LEVEL_WRITE),
        () -> statusOf(trashOf(report)));

    expectAnswer(trashStatus, HttpStatus.FORBIDDEN);

    assertThat(fixtures.isTrashed(report)).isFalse();
  }

  @Test
  @DisplayName("an item hidden from the caller while its trash waits for the row is no longer found, and stays live")
  void anItemHiddenWhileItsTrashWaitsIsNoLongerFound() {
    Mono<HttpStatus> trashStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(report),
        fixtures.policyWritten(report, EVERYONE, LEVEL_NONE),
        () -> statusOf(trashOf(report)));

    expectAnswer(trashStatus, HttpStatus.NOT_FOUND);

    assertThat(fixtures.isTrashed(report)).isFalse();
  }

  @Test
  @DisplayName("a policy lowered on an item inside while the folder's trash waits for the row leaves the folder live")
  void aPolicyLoweredInsideWhileTheFoldersTrashWaitsLeavesItLive() {
    Mono<HttpStatus> trashStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(archive),
        fixtures.policyWritten(deepest, EVERYONE, LEVEL_WRITE),
        () -> statusOf(forcedTrashOf(archive)));

    expectAnswer(trashStatus, HttpStatus.FORBIDDEN);

    assertThat(fixtures.isTrashed(archive)).isFalse();
  }

  @Test
  @DisplayName("an item created in an empty folder while its trash waits for the row leaves the folder live")
  void anItemCreatedInsideWhileTheFoldersTrashWaitsLeavesItLive() {
    Mono<Void> itemCreatedInside = fixtures.sql("""
            insert into node (company_id, parent_id, created_by, owner, kind_rank, name)
            values (1, %d, 'seed', 'seed', 1, 'late.txt')
            """.formatted(empty))
        .then();

    Mono<HttpStatus> trashStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(empty), itemCreatedInside, () -> statusOf(trashOf(empty)));

    expectAnswer(trashStatus, HttpStatus.CONFLICT);

    assertThat(fixtures.isTrashed(empty)).isFalse();
  }

  private WebTestClient.RequestHeadersSpec<?> trashRequest(long itemId, String query) {
    return client.mutateWith(alice()).delete().uri(itemPath(itemId) + query);
  }

  private WebTestClient.ResponseSpec trashOf(long itemId) {
    return trashRequest(itemId, "").exchange();
  }

  private WebTestClient.ResponseSpec forcedTrashOf(long itemId) {
    return trashRequest(itemId, WITH_ITS_CONTENT).exchange();
  }

  private WebTestClient.ResponseSpec conditionalTrashOf(long itemId, String ifMatch) {
    return trashRequest(itemId, "")
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .exchange();
  }

  private String storedText(String query) {
    String text = fixtures.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one()
        .block();

    return Objects.requireNonNull(text);
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.rowHeldAsAnUpdateHoldsIt;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.currentTagOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.restorationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ANCESTOR_TRASHED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.NAME_TAKEN;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Restoring an item from the trash")
class ItemRestoreIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long archive;
  private long old;

  @BeforeEach
  void seedAFolderHoldingATrashedFileAndATrashedFolderWithContent() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Archive'), (1, 'live.txt')");
    report = fixtures.idOf(ACME, "report.pdf");
    archive = fixtures.idOf(ACME, "Archive");

    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'old.txt'), (1, 'kept.txt')");
    old = fixtures.idOf(ACME, "old.txt");

    fixtures.trash(old);
    fixtures.trash(archive);
    fixtures.trash(report);
  }

  @Test
  @DisplayName("a restored file is back in its folder under its name, and the answer is what a read of it returns")
  void aRestoredFileIsBackInItsFolder() {
    EntityExchangeResult<Item> restoration = restorationOf(report)
        .expectStatus().isOk()
        .expectHeader().contentType(MediaType.APPLICATION_JSON)
        .expectBody(Item.class)
        .returnResult();
    Item restored = Objects.requireNonNull(restoration.getResponseBody());

    assertThat(restored.getId()).isEqualTo(wireIdOf(report));
    assertThat(restored.getName()).isEqualTo("report.pdf");
    assertThat(restored.getParentId()).isEqualTo(wireIdOf(projects));
    assertThat(restored.getTrashedAt()).isNull();
    assertThat(restoration.getResponseHeaders().getETag()).isNotNull().isEqualTo(currentTagOf(client, report, alice()));
    assertThat(namesWalking(client, childrenPath(projects), alice())).containsExactly("live.txt", "report.pdf");
  }

  @Test
  @DisplayName("a restored folder brings back what was trashed with it, and not what was trashed on its own before")
  void aRestoredFolderBringsBackWhatWasTrashedWithIt() {
    restorationOf(archive).expectStatus().isOk();

    assertThat(namesWalking(client, childrenPath(archive), alice())).containsExactly("kept.txt");
    assertThat(fixtures.isTrashed(old)).isTrue();
  }

  @Test
  @DisplayName("an item below a trashed folder is refused until that folder is restored")
  void anItemBelowATrashedFolderIsRefusedUntilTheFolderIsRestored() {
    expectProblem(restorationOf(old), HttpStatus.CONFLICT, ANCESTOR_TRASHED);
    assertThat(fixtures.isTrashed(old)).isTrue();

    restorationOf(archive).expectStatus().isOk();
    restorationOf(old).expectStatus().isOk();

    assertThat(namesWalking(client, childrenPath(archive), alice())).containsExactly("kept.txt", "old.txt");
  }

  @Test
  @DisplayName("a live item that took the name, in any case, refuses the restore and is named")
  void aLiveItemThatTookTheNameRefusesTheRestoreAndIsNamed() {
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'Report.PDF')");
    long holder = fixtures.idOf(ACME, "Report.PDF");

    restorationOf(report)
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(holder));

    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  @Test
  @DisplayName("a live item, one that would be hidden if live, the root and an absent id answer alike")
  void whatIsNotInTheCallersTrashAnswersLikeAnAbsentId() {
    long live = fixtures.idOf(ACME, "live.txt");
    long root = fixtures.rootOf(ACME);
    fixtures.writePolicy(report, EVERYONE, LEVEL_NONE);

    for (long notInTheCallersTrash : List.of(live, report, root, 999_999L)) {
      expectProblem(restorationOf(notInTheCallersTrash), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }

    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  @Test
  @DisplayName("a caller who may see the item but not write to its folder leaves it in the trash")
  void aCallerWhoMayNotWriteToTheFolderLeavesTheItemInTheTrash() {
    fixtures.writePolicy(projects, EVERYONE, LEVEL_READ);

    expectProblem(restorationOf(report), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  @Test
  void aTopLevelFolderIsRestoredToTheTopLevel() {
    fixtures.trash(projects);

    restorationOf(projects).expectStatus().isOk();

    assertThat(namesWalking(client, TOP_LEVEL, alice())).containsExactly("Projects");
  }

  @Test
  @DisplayName("a policy lowered on the folder while the restore waits for the row leaves the item in the trash")
  void aPolicyLoweredOnTheFolderWhileTheRestoreWaitsLeavesTheItemInTheTrash() {
    Mono<HttpStatus> restoreStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(report),
        fixtures.policyWritten(projects, EVERYONE, LEVEL_READ),
        () -> statusOf(restorationOf(report)));

    expectAnswer(restoreStatus, HttpStatus.FORBIDDEN);

    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  @Test
  @DisplayName("an item hidden from the caller while its restore waits for the row is no longer found, and stays")
  void anItemHiddenWhileItsRestoreWaitsIsNoLongerFound() {
    Mono<HttpStatus> restoreStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(report),
        fixtures.policyWritten(report, EVERYONE, LEVEL_NONE),
        () -> statusOf(restorationOf(report)));

    expectAnswer(restoreStatus, HttpStatus.NOT_FOUND);

    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  @Test
  @DisplayName("a folder above the item's own trashed while the restore waits for the row leaves the item in the trash")
  void aFolderFurtherAboveTrashedWhileTheRestoreWaitsLeavesTheItemInTheTrash() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Drafts')");
    fixtures.insertChildren(fixtures.idOf(ACME, "Drafts"), "kind_rank, name", "(1, 'draft.txt')");
    long draft = fixtures.idOf(ACME, "draft.txt");
    fixtures.trash(draft);

    Mono<Void> folderFurtherAboveTrashed = fixtures
        .sql(trashing(projects))
        .then();
    Mono<HttpStatus> restoreStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(draft), folderFurtherAboveTrashed, () -> statusOf(restorationOf(draft)));

    expectAnswer(restoreStatus, HttpStatus.CONFLICT);

    assertThat(fixtures.isTrashed(draft)).isTrue();
  }

  @Test
  @DisplayName("a restore into a folder another transaction is trashing waits for it, and leaves the item in the trash")
  void aRestoreIntoAFolderBeingTrashedLeavesTheItemInTheTrash() {
    String trashedByAnother = trashing(projects);
    Mono<HttpStatus> restoreStatus = fixtures.answeredOnceTheOtherCommitted(
        trashedByAnother, () -> statusOf(restorationOf(report)));

    expectAnswer(restoreStatus, HttpStatus.CONFLICT);

    assertThat(fixtures.isTrashed(report)).isTrue();
  }

  private WebTestClient.ResponseSpec restorationOf(long itemId) {
    return client.mutateWith(alice()).post().uri(restorationPath(itemId)).exchange();
  }
}

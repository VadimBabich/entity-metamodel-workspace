package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.TRASH;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The trash empties itself: an item is removed for good 30 days after it was trashed")
class TrashExpiryIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  TrashPurgeSchedule schedule;

  @Autowired
  TrashSweepService sweep;

  @BeforeEach
  void seedAFolderOfItemsToTrash() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (1, 'expired.txt'), (1, 'recent.txt'), (1, 'live.txt'), (0, 'Expired'), (0, 'Recent')
        """);
    long expiredFolder = fixtures.idOf(ACME, "Expired");
    long recentFolder = fixtures.idOf(ACME, "Recent");

    fixtures.insertChildren(expiredFolder, "kind_rank, name", "(1, 'went-along.txt')");
    fixtures.insertChildren(recentFolder, "kind_rank, name", "(1, 'expired-inside.txt')");

    trashedDaysAgo(31, "expired.txt", "Expired", "expired-inside.txt");
    trashedDaysAgo(29, "recent.txt", "Recent");
  }

  @AfterEach
  void letVersionsBeDeletedAgain() {
    fixtures.allowDeletingVersions();
  }

  @Test
  @DisplayName("the trash listing names, for each item, the time from which it is removed: 30 days after its trashing")
  void theTrashListingNamesTheTimeOfRemoval() {
    List<Node> trashedItems = pageAt(client, TRASH, alice()).getItems();

    assertThat(trashedItems).hasSize(4);

    for (Node trashedItem : trashedItems) {
      OffsetDateTime trashedAt = Objects.requireNonNull(trashedItem.getTrashedAt());

      assertThat(trashedItem.getPurgeAt()).isEqualTo(trashedAt.plusDays(30));
    }
  }

  @Test
  @DisplayName("removes what was trashed more than 30 days ago, with all below it, and leaves the rest")
  void removesWhatWasTrashedLongEnoughAgoAndLeavesTheRest() {
    expiredItemsPurged();

    assertThat(fixtures.rowsOf("node where name in ('expired.txt', 'Expired', 'went-along.txt')")).isZero();
    assertThat(fixtures.rowsOf("node where name in ('recent.txt', 'Recent', 'live.txt', 'Projects')")).isEqualTo(4);
  }

  @Test
  @DisplayName("an item trashed on its own long ago is removed from inside a folder that was trashed later")
  void anItemTrashedOnItsOwnLongAgoIsRemovedFromInsideALaterTrashedFolder() {
    expiredItemsPurged();

    assertThat(fixtures.rowsOf("node where name = 'expired-inside.txt'")).isZero();
    assertThat(fixtures.rowsOf("node where name = 'Recent'")).isEqualTo(1);
  }

  @Test
  @DisplayName("the trash of every company is emptied, each under its own company")
  void theTrashOfEveryCompanyIsEmptied() {
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, created_by, owner, kind_rank, name, deleted_at)
        values (2, %d, 'seed', 'seed', 0, 'globex-expired', now() - interval '31 days')
        """.formatted(fixtures.rootOf(GLOBEX)));

    expiredItemsPurged();

    assertThat(fixtures.rowsOf("node where name in ('globex-expired', 'expired.txt')")).isZero();
  }

  @Test
  @DisplayName("each removed item is recorded in the audit trail under the job's name")
  void eachRemovedItemIsRecordedUnderTheJobsName() {
    fixtures.forgetRecordedChanges();

    expiredItemsPurged();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).hasSize(4);
          assertThat(recordedChanges).extracting(RecordedChange::actor).containsOnly("system:trash-purge");
          assertThat(recordedChanges).extracting(RecordedChange::action).containsOnly("delete");
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("an item the database refuses to remove stays, and the others are still removed")
  void anItemTheDatabaseRefusesToRemoveStaysAndTheOthersGo() {
    long expired = fixtures.idOf(ACME, "expired.txt");
    fixtures.writeVersion(expired, "acme/expired/1", 10, "2026-01-01T12:00:00Z");
    fixtures.refuseDeletingVersions();

    expiredItemsPurged();

    assertThat(fixtures.rowsOf("node where name = 'expired.txt'")).isEqualTo(1);
    assertThat(fixtures.rowsOf("node where name in ('Expired', 'went-along.txt', 'expired-inside.txt')")).isZero();
  }

  @Test
  @DisplayName("an item restored and trashed again while its removal waits for the row stays in the trash")
  void anItemTrashedAgainWhileItsRemovalWaitsStays() {
    long expired = fixtures.idOf(ACME, "expired.txt");
    String trashedAgainByAnother = trashing(expired);
    Mono<Boolean> purgedBehindTheOther = fixtures.answeredOnceTheOtherCommitted(
        trashedAgainByAnother, () -> schedule.purgeExpiredItems().thenReturn(true).block());

    expectAnswer(purgedBehindTheOther, true);

    assertThat(fixtures.rowsOf("node where node_id = " + expired)).isEqualTo(1);
  }

  @Test
  @DisplayName("an item restored and trashed again after the job chose it, and before the job reached it, stays")
  void anItemTrashedAgainAfterTheJobChoseItStays() {
    long expired = fixtures.idOf(ACME, "expired.txt");
    Instant now = Instant.now();
    Instant trashedBefore = now.minus(Duration.ofDays(30));
    PurgeableItem asTheJobChoseIt = new PurgeableItem(expired, 1L, now.minus(Duration.ofDays(31)), false);
    ActingParty job = new ActingParty(1L, TrashPurgeSchedule.JOB_NAME);
    fixtures.trash(expired);

    Mono<Boolean> purged = sweep.purgeExpired(asTheJobChoseIt, trashedBefore)
        .contextWrite(job::actingIn);

    StepVerifier.create(purged)
        .expectNext(false)
        .verifyComplete();

    assertThat(fixtures.rowsOf("node where node_id = " + expired)).isEqualTo(1);
  }

  private void trashedDaysAgo(int days, String... names) {
    for (String name : names) {
      fixtures.run("update node set deleted_at = now() - interval '%d days' where name = '%s'".formatted(days, name));
    }
  }

  private void expiredItemsPurged() {
    StepVerifier.create(schedule.purgeExpiredItems())
        .verifyComplete();
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_DELETE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.ListingRequests.OWN_AUDIT_RECORDS;
import static io.github.vadimbabich.workspace.support.ListingRequests.TRASH;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.operationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.restorationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.OPERATION_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.SqlStates.DEADLOCK_DETECTED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.AuditRecord;
import io.github.vadimbabich.workspace.contract.model.AuditRecordPage;
import io.github.vadimbabich.workspace.contract.model.AuditSubjectKind;
import io.github.vadimbabich.workspace.contract.model.Operation;
import io.github.vadimbabich.workspace.contract.model.OperationState;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The purge of a folder with content, accepted and done later")
class PurgeOperationIT {

  private static final int ITEMS_OF_A_LARGE_FOLDER = 4_000;
  private static final int SMALL_PURGES_BEFORE_THE_LARGE_ONE = 8;
  // Pages, not seconds: a busy machine makes a good plan slow, but it does not make it read more. A good plan reads
  // about 32 for each item; one that reads the company for each item reads over 100 at this size.
  private static final long MOST_PAGES_READ_PER_ITEM = 60;
  // A version, the check for its rendition and its blob add to that: 53 were measured before the purge released the
  // storage counters, 54 with one release for the whole purge, and about 140 with one for each version.
  private static final long MOST_PAGES_READ_PER_FILE_WITH_A_VERSION = 90;
  private static final int VERSIONS_WRITTEN_AT_ONCE = 500;
  private static final List<String> TABLES_A_PURGE_EMPTIES = List.of("node", "version", "blob");
  private static final Pattern PAGES_READ = Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  TrashPurgeSchedule schedule;

  @Autowired
  DatabaseClient applicationDatabase;

  private long projects;
  private long archive;
  private long kept;

  @BeforeEach
  void seedATrashedFolderHoldingAFileAndAFolderWithAnItemTrashedOnItsOwn() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Archive'), (0, 'Other'), (1, 'live.txt')");
    archive = fixtures.idOf(ACME, "Archive");

    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'kept.txt'), (0, 'Inner')");
    kept = fixtures.idOf(ACME, "kept.txt");
    long inner = fixtures.idOf(ACME, "Inner");
    fixtures.insertChildren(inner, "kind_rank, name", "(1, 'old.txt')");

    long other = fixtures.idOf(ACME, "Other");
    fixtures.insertChildren(other, "kind_rank, name", "(1, 'other.txt')");

    fixtures.run("update node set deleted_at = now() where name in ('old.txt', 'Archive', 'Other')");
  }

  @AfterEach
  void letVersionsBeDeletedAndTablesBeAnalyzedAgain() {
    fixtures.allowDeletingVersions();

    for (String table : TABLES_A_PURGE_EMPTIES) {
      fixtures.run("alter table " + table + " reset (autovacuum_enabled)");
    }
  }

  @Test
  @DisplayName("once the job has run, the folder is gone with everything below it and the operation has succeeded")
  void onceTheJobHasRunTheFolderIsGoneAndTheOperationHasSucceeded() {
    fixtures.writeVersion(kept, "acme/kept/1", 10, "2026-01-01T12:00:00Z");
    fixtures.writePolicy(kept, EVERYONE, LEVEL_DELETE);
    String operationId = acceptedPurgeOf(archive);

    acceptedPurgesRun();

    Operation finished = bodyAt(client, operationPath(operationId), alice(), Operation.class);
    assertThat(finished.getState()).isEqualTo(OperationState.SUCCEEDED);
    assertThat(finished.getFinishedAt()).isNotNull();
    assertThat(finished.getProblemType()).isNull();
    assertThat(fixtures.rowsOf("node where name in ('Archive', 'kept.txt', 'Inner', 'old.txt')")).isZero();
    assertThat(fixtures.rowsOf("version")).isZero();
    assertThat(fixtures.rowsOf("acl.access_policy where node_id = " + kept)).isZero();
    assertThat(fixtures.rowsOf("node where name in ('Other', 'other.txt', 'live.txt')")).isEqualTo(3);
  }

  @Test
  @DisplayName("the caller's own audit records do not say what a removed item was that they were not allowed to see")
  void onesOwnRecordsDoNotSayWhatAHiddenItemWas() {
    long hidden = fixtures.idOf(ACME, "old.txt");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.writeVersion(hidden, "acme/old/1", 10, "2026-01-01T12:00:00Z");
    fixtures.run("""
        with label as (insert into tag (company_id, name, created_by) values (1, 'secret', 'seed') returning tag_id)
        insert into item_tag (company_id, node_id, tag_id, attached_by) select 1, %d, tag_id, 'seed' from label
        """.formatted(hidden));
    acceptedPurgeOf(archive);

    acceptedPurgesRun();

    List<AuditRecord> ofTheHiddenItem = bodyAt(
        client, OWN_AUDIT_RECORDS + "?itemId=" + wireIdOf(hidden), alice(), AuditRecordPage.class).getItems();
    assertThat(ofTheHiddenItem).extracting(AuditRecord::getSubjectKind)
        .containsExactlyInAnyOrder(
            AuditSubjectKind.ITEM, AuditSubjectKind.VERSION, AuditSubjectKind.POLICY, AuditSubjectKind.TAG);
    assertThat(ofTheHiddenItem).extracting(AuditRecord::getChanges).allSatisfy(changes -> assertThat(changes).isEmpty());
  }

  @Test
  @DisplayName("every removed item and version is recorded in the audit trail under the caller who asked for the purge")
  void everyRemovedItemAndVersionIsRecordedUnderTheCallerWhoAsked() {
    fixtures.writeVersion(kept, "acme/kept/1", 10, "2026-01-01T12:00:00Z");
    String operationId = acceptedPurgeOf(archive);
    fixtures.forgetRecordedChanges();

    acceptedPurgesRun();

    assertThat(operationId).isNotBlank();
    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject)
              .containsExactlyInAnyOrder("item", "item", "item", "item", "version");
          assertThat(recordedChanges).extracting(RecordedChange::actor).containsOnly(ALICE);
          assertThat(recordedChanges).extracting(RecordedChange::action).containsOnly("delete");
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a folder restored before the job ran stays, and the operation fails as the same request would now")
  void aFolderRestoredBeforeTheJobRanStaysAndTheOperationFails() {
    String operationId = acceptedPurgeOf(archive);
    client.mutateWith(alice()).post().uri(restorationPath(archive)).exchange().expectStatus().isOk();

    acceptedPurgesRun();

    Operation finished = bodyAt(client, operationPath(operationId), alice(), Operation.class);
    assertThat(finished.getState()).isEqualTo(OperationState.FAILED);
    assertThat(finished.getFinishedAt()).isNotNull();
    assertThat(finished.getProblemType()).isEqualTo(URI.create(ITEM_NOT_FOUND));
    assertThat(fixtures.rowsOf("node where name in ('Archive', 'kept.txt', 'Inner', 'old.txt')")).isEqualTo(4);
  }

  @Test
  @DisplayName("a folder restored, filled and trashed again before the job ran stays, and the operation fails")
  void aFolderTrashedAgainBeforeTheJobRanStaysAndTheOperationFails() {
    String operationId = acceptedPurgeOf(archive);
    client.mutateWith(alice()).post().uri(restorationPath(archive)).exchange().expectStatus().isOk();
    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'added-meanwhile.txt')");
    fixtures.run("update node set deleted_at = now() + interval '1 second' where node_id = " + archive);

    acceptedPurgesRun();

    Operation finished = bodyAt(client, operationPath(operationId), alice(), Operation.class);
    assertThat(finished.getState()).isEqualTo(OperationState.FAILED);
    assertThat(finished.getProblemType()).isEqualTo(URI.create(ITEM_NOT_FOUND));
    assertThat(fixtures.rowsOf("node where name in ('Archive', 'kept.txt', 'added-meanwhile.txt')")).isEqualTo(3);
  }

  @Test
  @DisplayName("a folder moved out while the purge waits for its row stays with its content, and the rest is removed")
  void aFolderMovedOutWhileThePurgeWaitsStaysWithItsContent() {
    long inner = fixtures.idOf(ACME, "Inner");
    long movedAlong = fixtures.idOf(ACME, "old.txt");
    fixtures.writeVersion(movedAlong, "acme/old/1", 10, "2026-01-01T12:00:00Z");
    fixtures.writePolicy(inner, EVERYONE, LEVEL_DELETE);
    String operationId = acceptedPurgeOf(archive);

    acceptedPurgesRunOnceTheOtherCommitted(moveInto(projects, inner));

    assertThat(stateOf(operationId)).isEqualTo(OperationState.SUCCEEDED);
    assertThat(fixtures.rowsOf("node where node_id in (%d, %d)".formatted(inner, movedAlong))).isEqualTo(2);
    assertThat(fixtures.rowsOf("version where node_id = " + movedAlong)).isEqualTo(1);
    assertThat(fixtures.rowsOf("acl.access_policy where node_id = " + inner)).isEqualTo(1);
    assertThat(fixtures.rowsOf("node where name in ('Archive', 'kept.txt')")).isZero();
  }

  @Test
  @DisplayName("an item moved in while the purge waits is not removed unasked: the purge fails and removes nothing")
  void anItemMovedInWhileThePurgeWaitsIsNotRemoved() {
    long inner = fixtures.idOf(ACME, "Inner");
    long live = fixtures.idOf(ACME, "live.txt");
    String operationId = acceptedPurgeOf(archive);

    acceptedPurgesRunOnceTheOtherCommitted(moveInto(inner, live));

    assertThat(stateOf(operationId)).isEqualTo(OperationState.FAILED);
    assertThat(fixtures.rowsOf("node where name in ('Archive', 'kept.txt', 'Inner', 'old.txt', 'live.txt')"))
        .isEqualTo(5);
  }

  @Test
  @DisplayName("a purge the database refuses fails without a problem type, and the other accepted purge is still done")
  void aPurgeTheDatabaseRefusesFailsAndTheOtherIsStillDone() {
    fixtures.writeVersion(kept, "acme/kept/1", 10, "2026-01-01T12:00:00Z");
    String refusedOperationId = acceptedPurgeOf(archive);
    String otherOperationId = acceptedPurgeOf(fixtures.idOf(ACME, "Other"));
    fixtures.refuseDeletingVersions();

    acceptedPurgesRun();

    Operation refused = bodyAt(client, operationPath(refusedOperationId), alice(), Operation.class);
    Operation other = bodyAt(client, operationPath(otherOperationId), alice(), Operation.class);
    assertThat(refused.getState()).isEqualTo(OperationState.FAILED);
    assertThat(refused.getProblemType()).isNull();
    assertThat(other.getState()).isEqualTo(OperationState.SUCCEEDED);
    assertThat(fixtures.rowsOf("node where name in ('Archive', 'kept.txt', 'Inner', 'old.txt')")).isEqualTo(4);
    assertThat(namesWalking(client, TRASH, alice())).containsExactly("Archive");
  }

  @Test
  @DisplayName("a purge stopped by a deadlock stays pending, and the next run of the job does it")
  void aPurgeStoppedByADeadlockIsDoneByTheNextRun() {
    fixtures.writeVersion(kept, "acme/kept/1", 10, "2026-01-01T12:00:00Z");
    String operationId = acceptedPurgeOf(archive);
    fixtures.refuseDeletingVersions(DEADLOCK_DETECTED);

    acceptedPurgesRun();

    assertThat(stateOf(operationId)).isEqualTo(OperationState.PENDING);

    fixtures.allowDeletingVersions();
    acceptedPurgesRun();

    assertThat(stateOf(operationId)).isEqualTo(OperationState.SUCCEEDED);
    assertThat(fixtures.rowsOf("node where node_id = " + archive)).isZero();
  }

  @Test
  @DisplayName("a purge whose connection is lost stays pending, and the next run of the job does it")
  void aPurgeWhoseConnectionIsLostIsDoneByTheNextRun() {
    String operationId = acceptedPurgeOf(archive);
    String rowHeld = "select 1 from node where node_id = %d for update".formatted(kept);
    Mono<Void> waitingConnectionEnded = applicationDatabase
        .sql("select pg_terminate_backend(pid) from pg_locks where not granted")
        .then();

    Mono<Boolean> purgesDone = fixtures.answeredOnceTheOtherRolledBack(rowHeld, waitingConnectionEnded, () -> {
      acceptedPurgesRun();

      return true;
    });

    expectAnswer(purgesDone, true);

    assertThat(stateOf(operationId)).isEqualTo(OperationState.PENDING);

    acceptedPurgesRun();

    assertThat(stateOf(operationId)).isEqualTo(OperationState.SUCCEEDED);
  }

  @Test
  @DisplayName("a large purge reads few pages per item, also on the statistics of an almost empty company")
  void aLargePurgeReadsFewPagesPerItemOnStaleStatistics() {
    fixtures.seedAcme();
    keepTheStatisticsOfNow();
    fixtures.insertChildren(fixtures.rootOf(ACME), "kind_rank, name", "(0, 'Projects')");
    projects = fixtures.idOf(ACME, "Projects");
    long largeFolder = trashedFolderHolding("large", ITEMS_OF_A_LARGE_FOLDER);

    Mono<Long> pagesRead = Mono.usingWhen(
        fixtures.openConnection(), session -> pagesReadPurgingIn(session, largeFolder), FixtureDatabase::close);

    expectAnswerThat(pagesRead, PurgeOperationIT::areFewForALargeFolder);
    assertThat(fixtures.rowsOf("node where name = 'large' or name like 'file-%'")).isZero();
  }

  @Test
  @DisplayName("a session that removed small folders before reads few pages per item of a large one as well")
  void aSessionThatRemovedSmallFoldersReadsFewPagesPerItemOfALargeOne() {
    keepTheStatisticsOfNow();
    Connection session = Objects.requireNonNull(fixtures.openConnection().block());

    for (int round = 0; round < SMALL_PURGES_BEFORE_THE_LARGE_ONE; round++) {
      long smallFolder = trashedFolderHolding("small-" + round, 2);

      purgedIn(session, smallFolder).block();
    }

    long largeFolder = trashedFolderHolding("large", ITEMS_OF_A_LARGE_FOLDER);
    Mono<Long> pagesRead = pagesReadPurgingIn(session, largeFolder)
        .flatMap(pages -> FixtureDatabase.close(session).thenReturn(pages));

    expectAnswerThat(pagesRead, PurgeOperationIT::areFewForALargeFolder);
    assertThat(fixtures.rowsOf("node where node_id = " + largeFolder)).isZero();
  }

  @Test
  @DisplayName("a large purge of files with versions by many authors reads few pages per file as well")
  void aLargePurgeOfFilesWithVersionsReadsFewPagesPerFile() {
    keepTheStatisticsOfNow();
    long largeFolder = trashedFolderHolding("large", ITEMS_OF_A_LARGE_FOLDER);
    giveEachFileOfALargeFolderAVersion(largeFolder);

    Mono<Long> pagesRead = Mono.usingWhen(
        fixtures.openConnection(), session -> pagesReadPurgingIn(session, largeFolder), FixtureDatabase::close);

    expectAnswerThat(pagesRead, pages -> assertThat(pages / ITEMS_OF_A_LARGE_FOLDER)
        .as("pages read per file")
        .isBetween(1L, MOST_PAGES_READ_PER_FILE_WITH_A_VERSION));
    assertThat(fixtures.rowsOf("version")).isZero();
  }

  @Test
  @DisplayName("a second run of the job leaves a finished operation as it is")
  void aSecondRunLeavesAFinishedOperationAsItIs() {
    String operationId = acceptedPurgeOf(archive);
    acceptedPurgesRun();
    Operation afterTheFirstRun = bodyAt(client, operationPath(operationId), alice(), Operation.class);

    acceptedPurgesRun();

    Operation afterTheSecondRun = bodyAt(client, operationPath(operationId), alice(), Operation.class);
    assertThat(afterTheSecondRun).isEqualTo(afterTheFirstRun);
  }

  @Test
  @DisplayName("another caller of the company, an absent id and an id that is none answer alike")
  void anotherCallerAndAnAbsentIdAnswerAlike() {
    String operationId = acceptedPurgeOf(archive);

    expectProblem(client, operationPath(operationId), heidi(), HttpStatus.NOT_FOUND, OPERATION_NOT_FOUND);

    for (String namingNoOperation : List.of("999999", "0", "not-a-number")) {
      expectProblem(client, operationPath(namingNoOperation), alice(), HttpStatus.NOT_FOUND, OPERATION_NOT_FOUND);
    }
  }

  @Test
  @DisplayName("an operation is read for seven days after it finished and no longer, a pending one however old")
  void anOperationIsReadForSevenDaysAfterItFinished() {
    String finishedOperationId = acceptedPurgeOf(archive);
    String pendingOperationId = acceptedPurgeOf(fixtures.idOf(ACME, "Other"));
    fixtures.run("""
        update operation set state = 'succeeded', finished_at = now() - interval '6 days 23 hours'
        where operation_id = %s
        """.formatted(finishedOperationId));
    fixtures.run("update operation set created_at = now() - interval '60 days'");

    assertThat(stateOf(finishedOperationId)).isEqualTo(OperationState.SUCCEEDED);
    assertThat(stateOf(pendingOperationId)).isEqualTo(OperationState.PENDING);

    fixtures.run("update operation set finished_at = now() - interval '7 days 1 hour' where state = 'succeeded'");

    expectProblem(client, operationPath(finishedOperationId), alice(), HttpStatus.NOT_FOUND, OPERATION_NOT_FOUND);
  }

  @Test
  @DisplayName("accepting an operation removes the company's operations that finished more than seven days ago")
  void acceptingAnOperationRemovesTheExpiredOnes() {
    acceptedPurgeOf(archive);
    fixtures.run("update operation set state = 'failed', finished_at = now() - interval '8 days'");

    String newOperationId = acceptedPurgeOf(archive);

    assertThat(fixtures.rowsOf("operation")).isEqualTo(1);
    assertThat(fixtures.rowsOf("operation where operation_id = " + newOperationId)).isEqualTo(1);
  }

  private long trashedFolderHolding(String name, int files) {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, '%s')".formatted(name));
    long folder = fixtures.idOf(ACME, name);

    fixtures.run("""
        insert into node (company_id, parent_id, created_by, owner, kind_rank, name)
        select 1, %d, 'seed', 'seed', 1, 'file-' || n
        from generate_series(1, %d) n
        """.formatted(folder, files));
    fixtures.trash(folder);

    return folder;
  }

  /** In batches, because every version of a transaction changes the same counter row again. */
  private void giveEachFileOfALargeFolderAVersion(long folder) {
    for (int written = 0; written < ITEMS_OF_A_LARGE_FOLDER; written += VERSIONS_WRITTEN_AT_ONCE) {
      fixtures.run("""
          with file as (
            select node_id, 'purged/' || node_id as storage_key
            from node where parent_id = %d order by node_id offset %d limit %d
          ), stored as (
            insert into blob (company_id, storage_key) select 1, storage_key from file returning blob_id, storage_key
          )
          insert into version (company_id, node_id, blob_id, size_bytes, author)
          select 1, file.node_id, stored.blob_id, 10, 'author-' || file.node_id %% 50
          from file join stored using (storage_key)
          """.formatted(folder, written, VERSIONS_WRITTEN_AT_ONCE));
    }
  }

  private static Mono<Void> purgedIn(Connection session, long folder) {
    return FixtureDatabase.execute(session, "delete from purgeable_item where node_id = " + folder);
  }

  /** An automatic analysis during the test would replace the statistics the test is about. */
  private void keepTheStatisticsOfNow() {
    for (String table : TABLES_A_PURGE_EMPTIES) {
      fixtures.run("alter table " + table + " set (autovacuum_enabled = false)");
      fixtures.run("analyze " + table);
    }
  }

  /** Counts the pages of the trigger's statements and of the foreign-key checks they fire too. */
  private static Mono<Long> pagesReadPurgingIn(Connection session, long folder) {
    String explainedPurge = """
        explain (analyze, buffers, costs off, timing off)
        delete from purgeable_item where node_id = %d
        """.formatted(folder);

    return Flux.from(session.createStatement(explainedPurge).execute())
        .concatMap(result -> result.map(row -> Objects.requireNonNull(row.get(0, String.class))))
        .collectList()
        .map(planLines -> pagesReadIn(String.join("\n", planLines)));
  }

  private static long pagesReadIn(String plan) {
    Matcher wholeStatement = PAGES_READ.matcher(plan);
    assertThat(wholeStatement.find()).as(plan).isTrue();

    long foundInMemory = Long.parseLong(wholeStatement.group(1));
    String readFromDisk = Objects.requireNonNullElse(wholeStatement.group(2), "0");

    return foundInMemory + Long.parseLong(readFromDisk);
  }

  private static void areFewForALargeFolder(long pagesRead) {
    assertThat(pagesRead / ITEMS_OF_A_LARGE_FOLDER)
        .as("pages read per item")
        .isBetween(1L, MOST_PAGES_READ_PER_ITEM);
  }

  private String acceptedPurgeOf(long itemId) {
    Operation accepted = client.mutateWith(alice()).delete().uri(trashedItemPath(itemId)).exchange()
        .expectStatus().isAccepted()
        .expectBody(Operation.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(accepted).getId();
  }

  private OperationState stateOf(String operationId) {
    return bodyAt(client, operationPath(operationId), alice(), Operation.class).getState();
  }

  private void acceptedPurgesRun() {
    StepVerifier.create(schedule.purgeAcceptedItems())
        .verifyComplete();
  }

  private void acceptedPurgesRunOnceTheOtherCommitted(String heldStatement) {
    Mono<Boolean> purgesDone = fixtures.answeredOnceTheOtherCommitted(heldStatement, () -> {
      acceptedPurgesRun();

      return true;
    });

    expectAnswer(purgesDone, true);
  }

  private static String moveInto(long folderId, long itemId) {
    return "update node set parent_id = %d where node_id = %d".formatted(folderId, itemId);
  }
}

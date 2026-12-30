package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.execute;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.TestDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.function.Tuple2;

@WorkspaceIntegrationTest
@DisplayName("The upgrade of the audit trail in a database that is in use")
class AuditUpgradeIT {

  private static final String UPGRADED_DATABASE = "audit_upgrade";
  private static final String VERSION_BEFORE = "45";
  private static final String AUDIT_READING_VERSION = "46";
  private static final String TRANSACTION_NUMBER_VERSION = "51";

  @Autowired
  PostgreSQLContainer postgres;

  @Autowired
  Flyway applicationFlyway;

  private FixtureDatabase fixtures;
  private long file;

  @BeforeEach
  void seedAFileWithAVersionBeforeTheUpgrade() throws Exception {
    runInTheContainer("createdb", "--username", postgres.getUsername(), "--owner", TestDatabase.MIGRATION_ROLE,
        UPGRADED_DATABASE);
    migratedTo(VERSION_BEFORE);
    fixtures = TestDatabase.fixturesOf(postgres, UPGRADED_DATABASE);

    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'notes.txt')");
    file = fixtures.idOf(ACME, "notes.txt");
    fixtures.writeVersion(file, "acme/notes/1", 10, "2026-01-01T12:00:00Z");
  }

  @AfterEach
  void dropTheUpgradedDatabase() throws Exception {
    runInTheContainer("dropdb", "--username", postgres.getUsername(), "--force", UPGRADED_DATABASE);
  }

  @Test
  @DisplayName("the upgrade waits for a removal that is between its versions and its items, and both succeed")
  void theUpgradeWaitsForAnOpenRemoval() {
    Mono<Integer> migrationsRunBesideTheRemoval = Mono.usingWhen(
        fixtures.openConnection(), this::upgradedDuringARemovalIn, FixtureDatabase::close);

    expectAnswer(migrationsRunBesideTheRemoval, 1);

    assertThat(fixtures.rowsOf("node where node_id = " + file)).isZero();
  }

  @Test
  @DisplayName("records from before the transaction numbers keep number 0, and a later one has its transaction's")
  void onlyRecordsAfterTheUpgradeHaveATransactionNumber() {
    long recordsBefore = fixtures.rowsOf("audit.record");

    migratedTo(TRANSACTION_NUMBER_VERSION);
    fixtures.trash(file);

    assertThat(fixtures.rowsOf("audit.record where tx_number = 0")).isEqualTo(recordsBefore).isPositive();
    assertThat(fixtures.rowsOf("audit.record where tx_number = xmin::text::bigint")).isEqualTo(1);
  }

  // The order of the purge: the item's row, its versions, then the item, whose removal is recorded.
  private Mono<Integer> upgradedDuringARemovalIn(Connection removal) {
    Mono<Void> versionsRemoved = Mono.from(removal.beginTransaction())
        .then(execute(removal, "select 1 from node where node_id = %d for update".formatted(file)))
        .then(execute(removal, "delete from version where node_id = " + file));
    Mono<Integer> migrationsRun = Mono.fromCallable(() -> migratedTo(AUDIT_READING_VERSION))
        .subscribeOn(Schedulers.boundedElastic());
    Mono<Boolean> itemRemovedOnceTheUpgradeWaits = fixtures.aLockWaitedFor()
        .then(execute(removal, "delete from node where node_id = " + file))
        .then(Mono.from(removal.commitTransaction()))
        .thenReturn(true);

    return versionsRemoved.then(Mono.zip(migrationsRun, itemRemovedOnceTheUpgradeWaits))
        .map(Tuple2::getT1);
  }

  private int migratedTo(String version) {
    return Flyway.configure()
        .configuration(applicationFlyway.getConfiguration())
        .dataSource(TestDatabase.jdbcUrlOf(postgres, UPGRADED_DATABASE), TestDatabase.MIGRATION_ROLE,
            TestDatabase.MIGRATION_PASSWORD)
        .target(version)
        .load()
        .migrate()
        .migrationsExecuted;
  }

  private void runInTheContainer(String... command) throws Exception {
    ExecResult finished = postgres.execInContainer(command);

    assertThat(finished.getExitCode()).as(finished.getStderr()).isZero();
  }
}

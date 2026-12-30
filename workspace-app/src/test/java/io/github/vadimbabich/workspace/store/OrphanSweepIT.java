package io.github.vadimbabich.workspace.store;

import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.config.JobLocks;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.r2dbc.spi.Connection;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The sweep of objects no row names")
class OrphanSweepIT {

  private static final byte[] CONTENT = "bytes of a file".getBytes(StandardCharsets.UTF_8);

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  @Autowired
  OrphanSweepService sweep;

  @Autowired
  JobLocks jobLocks;

  @Autowired
  DatabaseClient database;

  @Autowired
  TransactionalOperator transactions;

  private long projects;
  private Set<String> keysBefore;

  // An object's age cannot be set, so a test moves the end of the grace period instead.
  private Instant afterEveryObject;
  private Instant beforeEveryObject;

  @BeforeEach
  void seedAFolderAndEmptyTheStore() {
    projects = fixtures.seedAcmeWithFolder("Projects");

    for (String leftByAnotherTest : storedObjects.keys()) {
      storedObjects.remove(leftByAnotherTest);
    }

    keysBefore = storedObjects.keys();
    afterEveryObject = Instant.now().plus(Duration.ofMinutes(5));
    beforeEveryObject = Instant.now().minus(Duration.ofMinutes(5));
  }

  @Test
  @DisplayName("an object older than the grace period that no row names is deleted")
  void anOldObjectNoRowNamesIsDeleted() {
    storedObjects.put(newKeyOf(1), CONTENT);

    SweepReport report = sweptWithObjectsOlderThan(afterEveryObject);

    assertThat(report).isEqualTo(new SweepReport(1, 0, 0, 0));
    assertThat(addedKeys()).isEmpty();
  }

  @Test
  @DisplayName("an object within the grace period stays: its upload may not have recorded it yet")
  void anObjectWithinTheGracePeriodStays() {
    storedObjects.put(newKeyOf(1), CONTENT);

    SweepReport report = sweptWithObjectsOlderThan(beforeEveryObject);

    assertThat(report).isEqualTo(SweepReport.NOTHING);
    assertThat(addedKeys()).hasSize(1);
  }

  @Test
  @DisplayName("the bytes of a file stay, and are read afterwards")
  void theBytesOfAFileStay() {
    long file = uploaded("kept.txt");

    SweepReport report = sweptWithObjectsOlderThan(afterEveryObject);

    assertThat(report).isEqualTo(SweepReport.NOTHING);
    client.mutateWith(alice()).get().uri(contentPath(file)).exchange()
        .expectStatus().isOk()
        .expectBody(byte[].class).isEqualTo(CONTENT);
  }

  @Test
  @DisplayName("the bytes of every company stay, whichever company the run could see")
  void theBytesOfEveryCompanyStay() {
    String keyOfAnotherCompany = newKeyOf(2);

    fixtures.insertGlobex();
    fixtures.run("insert into blob (company_id, storage_key) values (2, '%s')".formatted(keyOfAnotherCompany));
    storedObjects.put(keyOfAnotherCompany, CONTENT);

    SweepReport report = sweptWithObjectsOlderThan(afterEveryObject);

    assertThat(report).isEqualTo(SweepReport.NOTHING);
    assertThat(addedKeys()).containsExactly(keyOfAnotherCompany);
  }

  @Test
  @DisplayName("a key the application would not have made is counted and left")
  void aKeyOfAnotherFormatIsCountedAndLeft() {
    storedObjects.put("reports/2026.csv", CONTENT);
    storedObjects.put("1/not-a-uuid", CONTENT);
    storedObjects.put(newKeyOf(1), CONTENT);

    SweepReport report = sweptWithObjectsOlderThan(afterEveryObject);

    assertThat(report).isEqualTo(new SweepReport(1, 2, 0, 0));
    assertThat(addedKeys()).containsExactlyInAnyOrder("reports/2026.csv", "1/not-a-uuid");
  }

  @Test
  @DisplayName("a row whose bytes the store lacks is counted, and stays")
  void aRowWhoseBytesTheStoreLacksIsCounted() {
    uploaded("kept.txt");
    uploaded("lost.txt");
    storedObjects.remove(keyOf("lost.txt"));

    SweepReport report = sweptWithObjectsOlderThan(afterEveryObject);

    assertThat(report).isEqualTo(new SweepReport(0, 0, 0, 1));
    assertThat(fixtures.rowsOf("blob")).isEqualTo(2);
  }

  @Test
  @DisplayName("a row whose bytes were replaced behind the application is counted, and the bytes stay")
  void aRowWhoseBytesWereReplacedIsCounted() {
    uploaded("changed.txt");
    storedObjects.put(keyOf("changed.txt"), "other bytes".getBytes(StandardCharsets.UTF_8));

    SweepReport report = sweptWithObjectsOlderThan(afterEveryObject);

    assertThat(report).isEqualTo(new SweepReport(0, 0, 0, 1));
    assertThat(addedKeys()).hasSize(1);
  }

  @Test
  @DisplayName("an upload in parts that was never finished is aborted once older than the grace period")
  void anUnfinishedUploadOlderThanTheGracePeriodIsAborted() {
    storedObjects.beginUpload(newKeyOf(1));

    assertThat(sweptWithObjectsOlderThan(beforeEveryObject)).isEqualTo(SweepReport.NOTHING);
    assertThat(storedObjects.keysOfUnfinishedUploads()).hasSize(1);

    assertThat(sweptWithObjectsOlderThan(afterEveryObject)).isEqualTo(new SweepReport(0, 0, 1, 0));
    assertThat(storedObjects.keysOfUnfinishedUploads()).isEmpty();
  }

  @Test
  @DisplayName("an unfinished upload under a key the application would not have made is left, however old")
  void anUnfinishedUploadOfAnotherWriterIsLeft() {
    storedObjects.beginUpload("exports/archive.zip");

    assertThat(sweptWithObjectsOlderThan(afterEveryObject)).isEqualTo(SweepReport.NOTHING);
    assertThat(storedObjects.keysOfUnfinishedUploads()).containsExactly("exports/archive.zip");

    storedObjects.abortUploads();
  }

  @Test
  @DisplayName("while one sweep runs, a second does nothing")
  void whileOneSweepRunsASecondDoesNothing() {
    storedObjects.put(newKeyOf(1), CONTENT);

    Connection otherSweep = fixtures.openConnection().block();
    Objects.requireNonNull(otherSweep);

    try {
      FixtureDatabase.execute(otherSweep, "begin").block();
      FixtureDatabase.execute(otherSweep, "select pg_advisory_xact_lock(%d, %d)".formatted(
          OrphanSweepService.JOB_LOCKS, OrphanSweepService.ORPHAN_SWEEP)).block();

      StepVerifier.create(sweep.sweepUnlessAnotherRuns(afterEveryObject)).verifyComplete();
      assertThat(addedKeys()).hasSize(1);
    } finally {
      FixtureDatabase.close(otherSweep).block();
    }

    assertThat(sweptWithObjectsOlderThan(afterEveryObject)).isEqualTo(new SweepReport(1, 0, 0, 0));
  }

  @Test
  @DisplayName("a connection ends a transaction idle for 5 minutes, but not the one that switches this off for itself")
  void theIdleTimeoutIsSwitchedOffForOneTransactionOnly() {
    Mono<IdleTimeout> switchedOff = jobLocks.idleTimeoutSwitchedOff()
        .then(idleTimeout())
        .as(transactions::transactional);

    StepVerifier.create(switchedOff.zipWhen(during -> laterOnTheConnection(during.connectionId())))
        .assertNext(duringAndAfter -> {
          assertThat(duringAndAfter.getT1().setting()).isEqualTo("0");
          assertThat(duringAndAfter.getT2().setting()).isEqualTo("5min");
        })
        .verifyComplete();
  }

  // The pool gives each transaction any of its connections; a setting left behind shows only on the same one.
  private Mono<IdleTimeout> laterOnTheConnection(int connectionId) {
    return idleTimeout().as(transactions::transactional)
        .repeat(100)
        .filter(later -> later.connectionId() == connectionId)
        .next();
  }

  private Mono<IdleTimeout> idleTimeout() {
    return database.sql("select pg_backend_pid(), current_setting('idle_in_transaction_session_timeout')")
        .map(row -> new IdleTimeout(
            Objects.requireNonNull(row.get(0, Integer.class)), Objects.requireNonNull(row.get(1, String.class))))
        .one();
  }

  private record IdleTimeout(int connectionId, String setting) {
  }

  private SweepReport sweptWithObjectsOlderThan(Instant graceEndsAt) {
    return Objects.requireNonNull(sweep.sweepUnlessAnotherRuns(graceEndsAt).block());
  }

  private Set<String> addedKeys() {
    Set<String> addedKeys = new HashSet<>(storedObjects.keys());
    addedKeys.removeAll(keysBefore);

    return addedKeys;
  }

  private String keyOf(String fileName) {
    return fixtures.sql("""
            select blob.storage_key
            from blob
            join version using (company_id, blob_id)
            join node using (company_id, node_id)
            where node.name = :name
            """)
        .bind("name", fileName)
        .map(row -> row.get(0, String.class))
        .one()
        .block();
  }

  private static String newKeyOf(long companyId) {
    return companyId + "/" + UUID.randomUUID();
  }

  private long uploaded(String name) {
    Item item = client.mutateWith(alice()).post().uri(filesPath(projects) + "?name=" + name)
        .bodyValue(CONTENT).exchange()
        .expectStatus().isCreated().expectBody(Item.class).returnResult().getResponseBody();

    return WireIdentifiers.storedIdOf(Objects.requireNonNull(item).getId());
  }
}

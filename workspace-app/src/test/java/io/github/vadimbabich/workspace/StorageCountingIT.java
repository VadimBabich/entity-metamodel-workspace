package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.limitingUserStorage;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.SqlStates.STORAGE_LIMIT_REACHED;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.postgresql.api.PostgresqlException;
import io.r2dbc.spi.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@WorkspaceIntegrationTest
@DisplayName("Stored bytes are counted for the company and each user, and never pass a limit")
class StorageCountingIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;
  private static final String BOB = "sub-bob";
  private static final String CAROL = "sub-carol";
  private static final int WRITERS = 16;
  private static final int UPLOADS_OF_A_WRITER = 5;
  private static final long FILE_BYTES = 100;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  WebTestClient client;

  @Autowired
  Flyway applicationFlyway;

  private final List<Long> files = new ArrayList<>();
  private long file;
  private long archive;
  private long globexFile;

  // A file for each writer: a version locks its file's row, so writers of one file would not meet at the counters.
  @BeforeEach
  void seedFilesInTwoCompanies() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    files.clear();

    for (int number = 0; number < WRITERS; number++) {
      String name = "file-" + number;

      fixtures.insertChildren(projects, "kind_rank, name", "(1, '%s')".formatted(name));
      files.add(fixtures.idOf(ACME, name));
    }

    fixtures.insertChildren(fixtures.rootOf(ACME), "kind_rank, name", "(0, 'Archive')");
    file = files.getFirst();
    archive = fixtures.idOf(ACME, "Archive");
    seedGlobexWithAFile();
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/shared'), (2, 'globex/shared')");
  }

  @Test
  @DisplayName("sixteen writers at once stop exactly at the company's limit")
  void concurrentWritersStopExactlyAtTheCompanysLimit() {
    fixtures.limitCompanyStorage(ACME_ID, 20 * FILE_BYTES);

    expectAnswerThat(outcomesOfConcurrentUploadsBy(List.of(ALICE, HEIDI)), outcomes -> {
      assertThat(outcomes).filteredOn("stored"::equals).hasSize(20);
      assertThat(outcomes).filteredOn("company"::equals).hasSize(WRITERS * UPLOADS_OF_A_WRITER - 20);
    });

    assertThat(usedByTheCompany(ACME_ID)).isEqualTo(20 * FILE_BYTES);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("sixteen writers at once stop exactly at each user's limit")
  void concurrentWritersStopExactlyAtEachUsersLimit() {
    fixtures.limitUserStorage(ACME_ID, ALICE, 3 * FILE_BYTES);
    fixtures.limitUserStorage(ACME_ID, HEIDI, 7 * FILE_BYTES);

    expectAnswerThat(outcomesOfConcurrentUploadsBy(List.of(ALICE, HEIDI)), outcomes -> {
      assertThat(outcomes).filteredOn("stored"::equals).hasSize(10);
      assertThat(outcomes).filteredOn("user"::equals).hasSize(WRITERS * UPLOADS_OF_A_WRITER - 10);
    });

    assertThat(usedBy(ACME_ID, ALICE)).isEqualTo(3 * FILE_BYTES);
    assertThat(usedBy(ACME_ID, HEIDI)).isEqualTo(7 * FILE_BYTES);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("with a limit below the usage one more byte is refused, and a purge still succeeds")
  void aLimitBelowTheUsageRefusesOneMoreByteButNoPurge() {
    fixtures.run(versionBy(ALICE, file, 900));
    fixtures.limitCompanyStorage(ACME_ID, 500);

    assertRefused(versionBy(ALICE, files.getLast(), 1), new Refusal("company", 500, 900, 1));

    purge(file);

    assertThat(fixtures.rowsOf("version")).isZero();
    assertThat(usedByTheCompany(ACME_ID)).isZero();
    assertThat(usedBy(ACME_ID, ALICE)).isZero();
  }

  @Test
  void aLimitOfZeroRefusesEverything() {
    fixtures.limitUserStorage(ACME_ID, ALICE, 0);

    assertRefused(versionBy(ALICE, file, 1), new Refusal("user", 0, 0, 1));

    fixtures.limitCompanyStorage(ACME_ID, 0);

    assertRefused(versionBy(HEIDI, file, 1), new Refusal("company", 0, 0, 1));
  }

  @Test
  @DisplayName("a company and a user without a limit of their own have the defaults: 10 GB and 1 GB")
  void withoutALimitOfTheirOwnTheDefaultsHold() {
    long companyDefault = 10L << 30;
    long userDefault = 1L << 30;

    fixtures.run(versionBy(ALICE, file, userDefault));

    assertRefused(versionBy(ALICE, file, 1), new Refusal("user", userDefault, userDefault, 1));

    fixtures.limitUserStorage(ACME_ID, HEIDI, 2 * companyDefault);
    fixtures.run(versionBy(HEIDI, file, companyDefault - userDefault));

    assertRefused(versionBy(HEIDI, file, 1), new Refusal("company", companyDefault, companyDefault, 1));
  }

  @Test
  void whenBothLimitsWouldBePassedTheRefusalNamesTheCompany() {
    fixtures.limitCompanyStorage(ACME_ID, 100);
    fixtures.limitUserStorage(ACME_ID, ALICE, 50);

    assertRefused(versionBy(ALICE, file, 101), new Refusal("company", 100, 0, 101));
  }

  @Test
  void aPersonInTwoCompaniesIsCountedInEachSeparately() {
    fixtures.limitUserStorage(ACME_ID, ALICE, 100);
    fixtures.run(versionBy(ALICE, file, 100));

    fixtures.run(versionBy(ALICE, globexFile, 300));

    assertRefused(versionBy(ALICE, file, 1), new Refusal("user", 100, 100, 1));
    assertThat(usedBy(ACME_ID, ALICE)).isEqualTo(100);
    assertThat(usedBy(GLOBEX_ID, ALICE)).isEqualTo(300);
    assertThat(usedByTheCompany(GLOBEX_ID)).isEqualTo(300);
  }

  @Test
  @DisplayName("a file handed to another owner stays charged to the person who uploaded it")
  void aHandOverChangesNoCounter() {
    fixtures.run(versionBy(ALICE, file, 100));

    fixtures.ownedBy(file, HEIDI);

    assertThat(usedBy(ACME_ID, ALICE)).isEqualTo(100);
    assertThat(fixtures.rowsOf("user_storage")).isOne();
  }

  @Test
  @DisplayName("after a restart a changed default holds for whoever has no limit of their own, and for nobody else")
  void aChangedDefaultHoldsAfterARestartForWhoeverHasNoLimitOfTheirOwn() {
    fixtures.limitCompanyStorage(GLOBEX_ID, 2_000);
    fixtures.limitUserStorage(ACME_ID, HEIDI, 400);

    try {
      startedWith(Map.of("companyStorageDefault", "1000 bytes", "userStorageDefault", "300 bytes"));

      assertRefused(versionBy(ALICE, file, 301), new Refusal("user", 300, 0, 301));
      assertRefused(versionBy(HEIDI, file, 401), new Refusal("user", 400, 0, 401));
      assertRefused(versionBy(ALICE, file, 1_001), new Refusal("company", 1_000, 0, 1_001));
      assertRefused(versionBy(ALICE, globexFile, 2_001), new Refusal("company", 2_000, 0, 2_001));
    } finally {
      applicationFlyway.migrate();
    }

    fixtures.run(versionBy(ALICE, file, 1_001));
  }

  @Test
  @DisplayName("a copy with tags commits while a purge of the company waits between its versions and its tags")
  void aCopyWithTagsCommitsWhileAPurgeWaitsBehindItsVersions() {
    long copiedFile = files.getLast();
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run(versionBy(ALICE, copiedFile, 30));
    tag(file);
    tag(copiedFile);
    fixtures.trash(file);

    Mono<Void> copyCommitted = Mono.<Void>fromRunnable(() -> expectCopied(copiedFile))
        .subscribeOn(Schedulers.boundedElastic());
    Mono<Boolean> purged = fixtures.answeredOnceTheOtherRolledBack(
        tagLinkHeld(file), copyCommitted, () -> purgedFromTheTrash(file));

    expectAnswer(purged, true);
    assertThat(fixtures.rowsOf("node where node_id = " + file)).isZero();
    assertThat(usedByTheCompany(ACME_ID)).isEqualTo(60);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("versions deleted by one statement are released once, for each company and author")
  void aDirectDeleteReleasesTheVersionsOnce() {
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run(versionBy(HEIDI, file, 20));
    fixtures.run(versionBy(ALICE, files.getLast(), 3));
    fixtures.run(versionBy(ALICE, globexFile, 50));

    fixtures.run("delete from version where node_id in (%d, %d)".formatted(file, globexFile));

    assertThat(usedByTheCompany(ACME_ID)).isEqualTo(3);
    assertThat(usedBy(ACME_ID, ALICE)).isEqualTo(3);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  void aPurgeReleasesTheVersionsOnce() {
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run(versionBy(HEIDI, file, 20));
    fixtures.run(versionBy(ALICE, files.getLast(), 300));

    purge(file);

    assertThat(usedByTheCompany(ACME_ID)).isEqualTo(300);
    assertThat(usedBy(ACME_ID, ALICE)).isEqualTo(300);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("a counter that is too low does not block a delete or a purge, and ends at 0")
  void aCounterThatIsTooLowEndsAtZero() {
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run(versionBy(HEIDI, files.getLast(), 100));
    fixtures.run("update company_storage set used_bytes = 10");
    fixtures.run("update user_storage set used_bytes = 10");

    fixtures.run("delete from version where node_id = " + file);
    purge(files.getLast());

    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("a repair corrects every wrong counter, tells each, and leaves the limits as they are")
  void aRepairCorrectsEveryWrongCounter() {
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run(versionBy(HEIDI, file, 20));
    fixtures.run(versionBy(BOB, file, 3));
    fixtures.run(versionBy(ALICE, globexFile, 50));
    fixtures.limitCompanyStorage(ACME_ID, 7_000);
    fixtures.limitUserStorage(ACME_ID, CAROL, 5_000);
    fixtures.run("update company_storage set used_bytes = 1");
    fixtures.run("update user_storage set used_bytes = 40 where sub in ('%s', '%s')".formatted(ALICE, CAROL));
    fixtures.run("delete from user_storage where sub = '%s'".formatted(HEIDI));

    expectAnswerThat(repairOfAcme(), corrected -> assertThat(corrected).containsExactlyInAnyOrder(
        "company 1 -> 123", ALICE + " 40 -> 100", HEIDI + " 0 -> 20", CAROL + " 40 -> 0"));

    expectAnswer(repairOfAcme(), List.of());
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).containsExactlyInAnyOrder(
        "company 2, all: 1 recorded, 50 stored", "company 2, %s: 40 recorded, 50 stored".formatted(ALICE));
    assertThat(fixtures.rowsOf("company_storage where company_id = 1 and limit_bytes = 7000")).isOne();
    assertThat(limitOf(CAROL)).isEqualTo(5_000);
  }

  @ParameterizedTest(name = "with rows of the counters: {0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a repair waits for a charge that has fired and is not committed, and keeps it")
  void aRepairWaitsForAChargeThatHasFired(boolean countersExist) {
    if (countersExist) {
      seedAVersionWithFalsifiedCounters();
    } else {
      seedAVersionWithoutCounters();
    }

    String firedCharge = versionBy(ALICE, files.getLast(), 30) + "; set constraints all immediate";

    Mono<List<String>> repair = fixtures.answeredOnceTheOtherCommitted(firedCharge, this::repaired);

    expectAnswerThat(repair, corrected -> assertThat(corrected).hasSize(2));
    assertCountersEqualTheirVersions(130);
  }

  @Test
  @DisplayName("a repair does not wait for a charge that has not fired, and the charge is added at its commit")
  void aRepairDoesNotWaitForAChargeThatHasNotFired() {
    seedAVersionWithFalsifiedCounters();

    Mono<List<String>> repairBesideAnUpload = Mono.usingWhen(
        fixtures.openConnection(),
        this::repairedBeforeTheCommitOf,
        FixtureDatabase::close);

    expectAnswerThat(repairBesideAnUpload, corrected -> assertThat(corrected).hasSize(2));
    assertCountersEqualTheirVersions(130);
  }

  @ParameterizedTest(name = "with rows of the counters: {0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a repair finishes while a purge waits behind its versions, and the purge then releases them")
  void aRepairFinishesWhileAPurgeWaitsBehindItsVersions(boolean countersExist) {
    long purgedFile = files.getLast();
    fixtures.run(versionBy(HEIDI, purgedFile, 30));
    tag(purgedFile);
    fixtures.trash(purgedFile);
    if (countersExist) {
      seedAVersionWithFalsifiedCounters();
    } else {
      seedAVersionWithoutCounters();
    }

    Mono<Void> repairFinished = repairOfAcme().then();
    Mono<Boolean> purged = fixtures.answeredOnceTheOtherRolledBack(
        tagLinkHeld(purgedFile), repairFinished, () -> purgedFromTheTrash(purgedFile));

    expectAnswer(purged, true);
    assertCountersEqualTheirVersions(100);
  }

  @Test
  @DisplayName("a repair waits for a purge that has released its versions and is not committed, also without a counter")
  void aRepairWaitsForAPurgeThatHasReleased() {
    long purgedFile = files.getLast();
    fixtures.run(versionBy(HEIDI, purgedFile, 30));
    fixtures.trash(purgedFile);
    seedAVersionWithoutCounters();

    Mono<List<String>> repair = fixtures.answeredOnceTheOtherCommitted(
        "delete from purgeable_item where node_id = " + purgedFile, this::repaired);

    expectAnswerThat(repair, corrected ->
        assertThat(corrected).containsExactlyInAnyOrder("company 0 -> 100", ALICE + " 0 -> 100"));
    assertCountersEqualTheirVersions(100);
  }

  @ParameterizedTest(name = "with a row of the user: {0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a limit an administrator sets during a repair is kept, and the counter is corrected all the same")
  void aLimitSetDuringARepairIsKept(boolean countersExist) {
    if (countersExist) {
      seedAVersionWithFalsifiedCounters();
    } else {
      seedAVersionWithoutCounters();
    }

    Mono<List<String>> repair = fixtures.answeredOnceTheOtherCommitted(
        limitingUserStorage(ACME_ID, ALICE, 5_000), this::repaired);

    expectAnswerThat(repair, corrected -> assertThat(corrected).hasSize(2));
    assertThat(limitOf(ALICE)).isEqualTo(5_000);
    assertCountersEqualTheirVersions(100);
  }

  @ParameterizedTest
  @ValueSource(strings = {"company_storage", "user_storage"})
  @DisplayName("the database times a change of a limit; a charge has no changer and leaves that time alone")
  void theDatabaseTimesAChangeOfALimit(String counters) {
    fixtures.run(versionBy(ALICE, file, 100));
    assertThat(fixtures.rowsOf(counters + " where changed_by is null and changed_at is null")).isOne();

    fixtures.run("update %s set limit_bytes = 500, changed_by = 'administrator'".formatted(counters));
    assertThat(fixtures.rowsOf(counters + " where changed_at > now() - interval '1 minute'")).isOne();

    fixtures.run("update %s set changed_at = '2026-01-01'".formatted(counters));
    fixtures.run(versionBy(ALICE, file, 100));
    assertThat(fixtures.rowsOf(counters + " where used_bytes = 200 and changed_at = '2026-01-01'")).isOne();
  }

  private record Refusal(String scope, long limit, long used, long requested) {

    static Refusal of(Throwable failure) {
      PostgresqlException databaseError = (PostgresqlException) NestedExceptionUtils.getMostSpecificCause(failure);
      JsonNode detail = JSON.readTree(databaseError.getErrorDetails().getDetail().orElseThrow());

      return new Refusal(
          detail.required("scope").stringValue(),
          detail.required("limit").longValue(),
          detail.required("used").longValue(),
          detail.required("requested").longValue());
    }
  }

  private void seedGlobexWithAFile() {
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 0, 'Plans', 'seed', 'seed')
        """.formatted(fixtures.rootOf(GLOBEX)));
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 1, 'plan.txt', 'seed', 'seed')
        """.formatted(fixtures.idOf(GLOBEX, "Plans")));
    globexFile = fixtures.idOf(GLOBEX, "plan.txt");
  }

  /** Each outcome is "stored" or the scope of the limit that refused the upload. */
  private Mono<List<String>> outcomesOfConcurrentUploadsBy(List<String> authors) {
    List<Mono<List<String>>> writers = new ArrayList<>();

    for (long writtenFile : files) {
      writers.add(Mono.usingWhen(
          fixtures.openConnection(),
          connection -> outcomesOfUploads(connection, writtenFile, authors),
          FixtureDatabase::close));
    }

    return Flux.merge(Flux.fromIterable(writers), WRITERS)
        .concatMapIterable(outcomes -> outcomes)
        .collectList();
  }

  private static Mono<List<String>> outcomesOfUploads(Connection connection, long writtenFile, List<String> authors) {
    return Flux.range(0, UPLOADS_OF_A_WRITER)
        .map(upload -> authors.get((int) ((writtenFile + upload) % authors.size())))
        .concatMap(author -> outcomeOf(connection, versionBy(author, writtenFile, FILE_BYTES)))
        .collectList();
  }

  private static Mono<String> outcomeOf(Connection connection, String upload) {
    return FixtureDatabase.execute(connection, upload)
        .thenReturn("stored")
        .onErrorResume(refusal -> Mono.just(Refusal.of(refusal).scope()));
  }

  private void assertRefused(String upload, Refusal expected) {
    StepVerifier.create(fixtures.sql(upload).then())
        .expectErrorSatisfies(failure -> {
          assertThat(failure).satisfies(refusedWith(STORAGE_LIMIT_REACHED));
          assertThat(Refusal.of(failure)).isEqualTo(expected);
        })
        .verify();
  }

  private Mono<List<String>> repairedBeforeTheCommitOf(Connection upload) {
    return Mono.from(upload.beginTransaction())
        .then(FixtureDatabase.execute(upload, versionBy(ALICE, files.getLast(), 30)))
        .then(repairOfAcme())
        .delayUntil(_ -> upload.commitTransaction());
  }

  private void purge(long itemId) {
    fixtures.trash(itemId);
    purgedFromTheTrash(itemId);
  }

  private void seedAVersionWithFalsifiedCounters() {
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run("update company_storage set used_bytes = 7");
    fixtures.run("update user_storage set used_bytes = 7 where sub = '%s'".formatted(ALICE));
  }

  private void seedAVersionWithoutCounters() {
    fixtures.run(versionBy(ALICE, file, 100));
    fixtures.run("truncate company_storage, user_storage");
  }

  private void assertCountersEqualTheirVersions(long bytesOfTheCompany) {
    assertThat(usedByTheCompany(ACME_ID)).isEqualTo(bytesOfTheCompany);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  private List<String> repaired() {
    return Objects.requireNonNull(repairOfAcme().block());
  }

  private Mono<List<String>> repairOfAcme() {
    return fixtures.sql("""
            select coalesce(subject, 'company') || ' ' || recorded_bytes || ' -> ' || actual_bytes
            from repair_storage_counters(1)
            """)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList();
  }

  private long limitOf(String subject) {
    return fixtures.longSelectedBy(
        "select limit_bytes from user_storage where company_id = 1 and sub = :sub", Map.of("sub", subject));
  }

  private boolean purgedFromTheTrash(long itemId) {
    fixtures.run("delete from purgeable_item where node_id = " + itemId);

    return true;
  }

  private void tag(long itemId) {
    fixtures.run("""
        with label as (
          insert into tag (company_id, name, created_by) values (1, 'label of %1$d', 'seed') returning tag_id
        )
        insert into item_tag (company_id, node_id, tag_id, attached_by) select 1, %1$d, tag_id, 'seed' from label
        """.formatted(itemId));
  }

  /** Stops a purge of the item behind the deletion of its versions, which goes before that of its tag links. */
  private static String tagLinkHeld(long itemId) {
    return "select 1 from item_tag where node_id = %d for update".formatted(itemId);
  }

  private void expectCopied(long copiedFile) {
    client.mutateWith(alice()).post().uri(copiesPath(copiedFile))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("parentId", wireIdOf(archive)))
        .exchange()
        .expectStatus().isCreated();
  }

  private void startedWith(Map<String, String> changedPlaceholders) {
    Map<String, String> placeholders = new HashMap<>(applicationFlyway.getConfiguration().getPlaceholders());
    placeholders.putAll(changedPlaceholders);

    Flyway.configure()
        .configuration(applicationFlyway.getConfiguration())
        .placeholders(placeholders)
        .load()
        .migrate();
  }

  private long usedByTheCompany(long companyId) {
    return fixtures.longSelectedBy("select used_bytes from company_storage where company_id = " + companyId, Map.of());
  }

  private long usedBy(long companyId, String subject) {
    return fixtures.longSelectedBy(
        "select used_bytes from user_storage where company_id = " + companyId + " and sub = :sub",
        Map.of("sub", subject));
  }
}

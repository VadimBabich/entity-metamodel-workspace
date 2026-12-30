package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.SqlStates.INVALID_PARAMETER_VALUE;
import static io.github.vadimbabich.workspace.support.SqlStates.LOCK_NOT_AVAILABLE;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.config.AuditFunctions;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The months of the audit trail")
class AuditMonthsIT {

  private static final int MONTHS_CREATED_AHEAD = 119;
  private static final DateTimeFormatter MONTH_IN_A_NAME = DateTimeFormatter.ofPattern("yyyy_MM");
  private static final Duration LOCK_TIMEOUT = Duration.ofSeconds(1);
  // Far above the lock timeout, and below the 5 s after which these tests' connections cancel a statement.
  private static final Duration LONGEST_WAIT_FOR_A_LOCK = Duration.ofSeconds(4);

  @Autowired
  AuditFunctions auditFunctions;

  @Autowired
  AuditMonthsSchedule schedule;

  @Autowired
  FixtureDatabase fixtures;

  private YearMonth currentMonth;
  private long root;

  @BeforeEach
  void readTheCurrentMonth() {
    fixtures.seedAcme();
    root = fixtures.rootOf(ACME);
    currentMonth = YearMonth.from(dateSelectedBy("select (now() at time zone 'UTC')::date"));
  }

  @AfterEach
  void putBackTheMonths() {
    for (YearMonth month : existingMonths()) {
      if (month.isBefore(currentMonth)) {
        fixtures.run("drop table " + tableOf(month));
      }
    }

    for (int monthsFromNow = 0; monthsFromNow <= MONTHS_CREATED_AHEAD; monthsFromNow++) {
      createUnlessPresent(currentMonth.plusMonths(monthsFromNow));
    }
  }

  @Test
  @DisplayName("the earliest missing month is created first, one for each call, until none is missing")
  void theEarliestMissingMonthIsCreatedFirst() {
    YearMonth earlier = currentMonth.plusMonths(5);
    YearMonth later = currentMonth.plusMonths(MONTHS_CREATED_AHEAD);
    dropMonth(earlier);
    dropMonth(later);

    expectMonthsAhead(4);
    expectMonth(auditFunctions.createNextMissingMonth(), earlier);
    expectMonthsAhead(MONTHS_CREATED_AHEAD - 1);
    expectMonth(auditFunctions.createNextMissingMonth(), later);
    expectMonthsAhead(MONTHS_CREATED_AHEAD);
    StepVerifier.create(auditFunctions.createNextMissingMonth()).verifyComplete();
  }

  @Test
  @DisplayName("while a change is open a missing month is created without waiting, and another change commits")
  void aMonthIsCreatedBesideAnOpenChange() {
    YearMonth missing = currentMonth.plusMonths(7);
    dropMonth(missing);

    Mono<LocalDate> createdBesideTheChange = Mono.usingWhen(
        fixtures.openConnection(),
        open -> changeHeldIn(open)
            .then(auditFunctions.createNextMissingMonth())
            .delayUntil(_ -> fixtures.sql(folderNamed("meanwhile")).then()),
        FixtureDatabase::close);

    expectMonth(createdBesideTheChange, missing);
    assertThat(fixtures.rowsOf("node where name = 'meanwhile'")).isOne();
  }

  @Test
  @DisplayName("a record written into a created month takes the next id of the trail, and the month has every index")
  void aCreatedMonthIsLikeTheOthers() {
    YearMonth created = currentMonth.plusMonths(7);
    YearMonth fromTheMigration = currentMonth.plusMonths(8);
    dropMonth(created);
    expectMonth(auditFunctions.createNextMissingMonth(), created);

    fixtures.run("""
        insert into audit.record (recorded_at, actor, subject, action)
        values ('%s', 'seed', 'item', 'truncate')
        """.formatted(created.atEndOfMonth() + "T23:59:59Z"));

    assertThat(fixtures.rowsOf(tableOf(created))).isOne();
    assertThat(fixtures.rowsOf(tableOf(created) + """
         where record_id = (
          select last_value from pg_sequences
          where format('%I.%I', schemaname, sequencename) = pg_get_serial_sequence('audit.record', 'record_id'))
        """)).isOne();
    assertThat(indexesOf(created)).hasSize(7).isEqualTo(indexesOf(fromTheMigration));
  }

  @Test
  @DisplayName("while a change is open a drop gives up after about a second, and a later one succeeds")
  void aDropGivesUpBehindAnOpenChange() {
    YearMonth expired = currentMonth.minusMonths(14);
    createUnlessPresent(expired);

    Mono<LocalDate> droppedBesideTheChange = Mono.usingWhen(
        fixtures.openConnection(),
        open -> changeHeldIn(open).then(auditFunctions.dropOldestMonthBefore(firstKept())),
        FixtureDatabase::close);

    Duration waited = StepVerifier.create(droppedBesideTheChange)
        .expectErrorSatisfies(refusedWith(LOCK_NOT_AVAILABLE))
        .verify();

    assertThat(waited).isBetween(LOCK_TIMEOUT, LONGEST_WAIT_FOR_A_LOCK);
    assertThat(existingMonths()).contains(expired);
    expectMonth(auditFunctions.dropOldestMonthBefore(firstKept()), expired);
    assertThat(existingMonths()).doesNotContain(expired);
  }

  @Test
  @DisplayName("of two expired months the older stays dropped when the drop of the other fails")
  void aFailedDropKeepsTheOneBefore() {
    YearMonth older = currentMonth.minusMonths(14);
    YearMonth newer = currentMonth.minusMonths(13);
    createUnlessPresent(older);
    createUnlessPresent(newer);

    Mono<LocalDate> bothDropped = Mono.usingWhen(
        fixtures.openConnection(),
        reader -> readHeldIn(reader, newer)
            .then(auditFunctions.dropOldestMonthBefore(firstKept()))
            .then(auditFunctions.dropOldestMonthBefore(firstKept())),
        FixtureDatabase::close);

    StepVerifier.create(bothDropped)
        .expectErrorSatisfies(refusedWith(LOCK_NOT_AVAILABLE))
        .verify();

    assertThat(existingMonths()).doesNotContain(older).contains(newer);
  }

  @Test
  @DisplayName("a month is dropped only when it lies wholly before the date")
  void aMonthOnlyPartlyOlderStays() {
    YearMonth month = currentMonth.minusMonths(3);
    createUnlessPresent(month);

    StepVerifier.create(auditFunctions.dropOldestMonthBefore(month.atEndOfMonth())).verifyComplete();
    assertThat(existingMonths()).contains(month);

    expectMonth(auditFunctions.dropOldestMonthBefore(month.plusMonths(1).atDay(1)), month);
  }

  @Test
  @DisplayName("a date later than one month ago is refused, one month ago itself is not")
  void aDateLaterThanOneMonthAgoIsRefused() {
    LocalDate oneMonthAgo = dateSelectedBy("select ((now() at time zone 'UTC') - interval '1 month')::date");

    StepVerifier.create(auditFunctions.dropOldestMonthBefore(oneMonthAgo.plusDays(1)))
        .expectErrorSatisfies(refusedWith(INVALID_PARAMETER_VALUE))
        .verify();
    StepVerifier.create(auditFunctions.dropOldestMonthBefore(oneMonthAgo)).verifyComplete();
  }

  @Test
  @DisplayName("a run creates what is missing and drops what is expired, and keeps the month twelve months ago")
  void aRunCreatesWhatIsMissingAndDropsWhatIsExpired() {
    YearMonth missing = currentMonth.plusMonths(5);
    YearMonth alsoMissing = currentMonth.plusMonths(MONTHS_CREATED_AHEAD);
    YearMonth oldestKept = currentMonth.minusMonths(12);
    dropMonth(missing);
    dropMonth(alsoMissing);
    createUnlessPresent(currentMonth.minusMonths(14));
    createUnlessPresent(currentMonth.minusMonths(13));
    createUnlessPresent(oldestKept);

    StepVerifier.create(schedule.maintainMonths()).verifyComplete();

    expectMonthsAhead(MONTHS_CREATED_AHEAD);
    assertThat(existingMonths())
        .hasSize(1 + 1 + MONTHS_CREATED_AHEAD)
        .contains(oldestKept, currentMonth, missing, alsoMissing);
  }

  @Test
  @DisplayName("while another instance holds the lock of the job, a run changes no month")
  void aRunLeavesTheMonthsToAnotherInstance() {
    YearMonth missing = currentMonth.plusMonths(5);
    dropMonth(missing);

    Mono<Void> runBesideAnotherInstance = Mono.usingWhen(
        fixtures.openConnection(),
        otherInstance -> jobLockHeldIn(otherInstance).then(schedule.maintainMonths()),
        FixtureDatabase::close);

    StepVerifier.create(runBesideAnotherInstance).verifyComplete();

    assertThat(existingMonths()).doesNotContain(missing);
  }

  private static Mono<Void> jobLockHeldIn(Connection connection) {
    return Mono.from(connection.beginTransaction())
        .then(FixtureDatabase.execute(connection, "select pg_advisory_xact_lock(%d, %d)".formatted(
            AuditMonthsService.JOB_LOCKS, AuditMonthsService.AUDIT_MONTHS)));
  }

  // Its record locks audit.record, as every change of an audited table does.
  private Mono<Void> changeHeldIn(Connection connection) {
    return Mono.from(connection.beginTransaction())
        .then(FixtureDatabase.execute(connection, folderNamed("held open")));
  }

  private static Mono<Void> readHeldIn(Connection connection, YearMonth month) {
    return Mono.from(connection.beginTransaction())
        .then(FixtureDatabase.execute(connection, "select count(*) from " + tableOf(month)));
  }

  private String folderNamed(String name) {
    return """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, '%s', 'seed', 'seed')
        """.formatted(root, name);
  }

  private LocalDate firstKept() {
    return currentMonth.minusMonths(12).atDay(1);
  }

  private void expectMonthsAhead(int expected) {
    StepVerifier.create(auditFunctions.monthsAhead())
        .expectNext(expected)
        .verifyComplete();
  }

  private static void expectMonth(Mono<LocalDate> changedMonth, YearMonth expected) {
    StepVerifier.create(changedMonth)
        .expectNext(expected.atDay(1))
        .verifyComplete();
  }

  private void dropMonth(YearMonth month) {
    fixtures.run("drop table " + tableOf(month));
  }

  private void createUnlessPresent(YearMonth month) {
    fixtures.run("create table if not exists %s partition of audit.record for values from ('%s') to ('%s')".formatted(
        tableOf(month), month.atDay(1) + "T00:00:00Z", month.plusMonths(1).atDay(1) + "T00:00:00Z"));
  }

  private static String tableOf(YearMonth month) {
    return "audit.record_" + month.format(MONTH_IN_A_NAME);
  }

  private List<YearMonth> existingMonths() {
    return namesSelectedBy("""
        select right(month.relname, 7) from pg_inherits join pg_class month on month.oid = pg_inherits.inhrelid
        where pg_inherits.inhparent = 'audit.record'::regclass
        """)
        .map(name -> YearMonth.parse(name, MONTH_IN_A_NAME))
        .toList();
  }

  /** The definition of each index, without the names of the index and its table. */
  private List<String> indexesOf(YearMonth month) {
    return namesSelectedBy("""
        select regexp_replace(pg_get_indexdef(indexrelid), 'INDEX .* USING', 'INDEX USING') from pg_index
        where indrelid = '%s'::regclass and indisvalid
        """.formatted(tableOf(month)))
        .sorted()
        .toList();
  }

  private Stream<String> namesSelectedBy(String query) {
    List<String> names = fixtures.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList()
        .block();

    return Objects.requireNonNull(names).stream();
  }

  private LocalDate dateSelectedBy(String query) {
    LocalDate selected = fixtures.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, LocalDate.class)))
        .one()
        .block();

    return Objects.requireNonNull(selected);
  }
}

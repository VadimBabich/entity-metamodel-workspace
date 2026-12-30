package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.GenericPlan.indexNamesOf;
import static io.github.vadimbabich.workspace.support.GenericPlan.nodeTypesOf;
import static io.github.vadimbabich.workspace.support.GenericPlan.planNodesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;
import io.github.vadimbabich.workspace.audit.AuditQuery.Order;
import io.github.vadimbabich.workspace.audit.AuditQuery.Position;
import io.github.vadimbabich.workspace.audit.AuditQuery.TransactionPosition;
import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.domain.AuditRecord;
import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.query.ActorName;
import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.GenericPlan;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Slice;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;

@WorkspaceIntegrationTest
@DisplayName("Pages of the audit trail")
class AuditRecordRepositoryIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;
  private static final int ALL = 100;
  private static final String LATE_MARCH = "'2020-03-31 23:59Z'";
  private static final String EARLY_APRIL = "'2020-04-01 00:00Z'";

  // The migration creates no month before the one it runs in. Fixed ones make the tests independent of today.
  private static final String FIRST_QUARTER_ADDED = """
      create table audit.first_quarter partition of audit.record
        for values from ('2020-01-01 00:00Z') to ('2020-04-01 00:00Z')
      """;
  private static final String SECOND_QUARTER_ADDED = """
      create table audit.second_quarter partition of audit.record
        for values from ('2020-04-01 00:00Z') to ('2020-07-01 00:00Z')
      """;

  private static final String RECORD_BY_HEIDI = """
      insert into audit.record (company_id, actor, subject, action, item_id)
      values (1, 'sub-heidi', 'item', 'create', 1)
      """;

  @Autowired
  AuditRecordRepository records;

  @Autowired
  TransactionalOperator transactions;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  @BeforeEach
  void seedTwoCompaniesWithoutRecords() {
    fixtures.seedAcme();
    fixtures.insertGlobex();
    fixtures.run(FIRST_QUARTER_ADDED);
    fixtures.run(SECOND_QUARTER_ADDED);
    GenericPlan.createFunctionIn(fixtures);
    fixtures.forgetRecordedChanges();
  }

  @AfterEach
  void removeTheEarlierQuarters() {
    fixtures.run("drop table if exists audit.first_quarter, audit.second_quarter");
  }

  @Test
  @DisplayName("a page resumes after a record from more than a month ago, newest first, over the end of a partition")
  void aPageResumesAfterARecordFromMoreThanAMonthAgo() {
    long oldest = recordAt("'2020-02-10 12:00Z'");
    long justBeforeApril = recordAt(LATE_MARCH);
    long lastRead = recordAt(EARLY_APRIL);
    long newest = recordAt("now()");

    StepVerifier.create(firstPage(everythingOfAcme(), 2))
        .assertNext(page -> {
          assertThat(idsOf(page)).containsExactly(newest, lastRead);
          assertThat(page.hasNext()).isTrue();
        })
        .verifyComplete();

    StepVerifier.create(firstPage(everythingOfAcme(), 2).flatMap(page -> pageAfterTheLastOf(page, 2)))
        .assertNext(page -> {
          assertThat(idsOf(page)).containsExactly(justBeforeApril, oldest);
          assertThat(page.hasNext()).isFalse();
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("records of one time are listed once each, the highest id first, one page after the other")
  void recordsOfOneTimeAreNeitherSkippedNorRepeated() {
    long first = recordAt(EARLY_APRIL);
    long second = recordAt(EARLY_APRIL);
    long third = recordAt(EARLY_APRIL);

    Mono<List<Long>> idsOnePerPage = firstPage(everythingOfAcme(), 1)
        .expand(page -> pageAfterTheLastOf(page, 1).filter(Slice::hasContent))
        .map(page -> idsOf(page).getFirst())
        .collectList();

    StepVerifier.create(idsOnePerPage)
        .assertNext(listedIds -> assertThat(listedIds).containsExactly(third, second, first))
        .verifyComplete();
  }

  @Test
  @DisplayName("a record is read whole: its changed columns keep text, number, object and null as they were stored")
  void aRecordIsReadWhole() {
    fixtures.run("""
        insert into audit.record (recorded_at, company_id, actor, request_id, subject, action, outcome, problem_code,
                                  item_id, policy_id, changes, details)
        values ('2020-04-10 08:00:00.123456Z', 1, 'sub-alice', 'request-1', 'policy', 'update', 'refused',
                'permission-denied', 7, 8,
                '{"name": {"old": null, "new": "Plans"}, "level": {"old": 2, "new": 3},
                  "attributes": {"old": {"sub": "sub-heidi"}, "new": {}}}',
                '{"scope": "company", "limitBytes": 10}')
        """);

    StepVerifier.create(firstPage(everythingOfAcme(), ALL))
        .assertNext(page -> {
          AuditRecord policyChange = page.getContent().getFirst().auditRecord();

          assertThat(policyChange.recordedAt()).isEqualTo(Instant.parse("2020-04-10T08:00:00.123456Z"));
          assertThat(policyChange.companyId()).isEqualTo(ACME_ID);
          assertThat(policyChange.actor()).isEqualTo(ALICE);
          assertThat(policyChange.requestId()).isEqualTo("request-1");
          assertThat(policyChange.subject()).isEqualTo("policy");
          assertThat(policyChange.action()).isEqualTo("update");
          assertThat(policyChange.outcome()).isEqualTo("refused");
          assertThat(policyChange.problemCode()).isEqualTo("permission-denied");
          assertThat(policyChange.itemId()).isEqualTo(7);
          assertThat(policyChange.policyId()).isEqualTo(8);
          assertThat(policyChange.changes().members().get("name")).isEqualTo(bothValues(null, "Plans"));
          assertThat(policyChange.changes().members().get("level")).isEqualTo(bothValues(2, 3));
          assertThat(policyChange.changes().members().get("attributes"))
              .isEqualTo(bothValues(Map.of("sub", HEIDI), Map.of()));
          assertThat(policyChange.details().members())
              .containsOnly(entry("scope", "company"), entry("limitBytes", 10));
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("an actor is named as the record's own company knows them, and without a name where it does not")
  void anActorIsNamedAsTheRecordsCompanyKnowsThem() {
    fixtures.run("""
        insert into app_user (company_id, sub, username, display_name)
        values (1, 'sub-alice', 'alice', 'Alice of Acme'), (2, 'sub-alice', 'alice', 'Alice of Globex'),
               (2, 'sub-heidi', 'heidi', 'Heidi of Globex')
        """);
    recordBy(ALICE, ACME_ID);
    recordBy(HEIDI, ACME_ID);

    StepVerifier.create(firstPage(everythingOfAcme(), ALL))
        .assertNext(page -> {
          assertThat(page.getContent()).hasSize(2);
          assertThat(page.getContent().getFirst().actorName()).isEmpty();
          assertThat(page.getContent().getLast().actorName()).map(ActorName::getDisplayName)
              .contains("Alice of Acme");
        })
        .verifyComplete();
  }

  @Test
  void noRecordOfAnotherCompanyIsListed() {
    recordBy(ALICE, GLOBEX_ID);
    long acmes = recordBy(ALICE, ACME_ID);

    StepVerifier.create(firstPage(everythingOfAcme(), ALL))
        .assertNext(page -> assertThat(idsOf(page)).containsExactly(acmes))
        .verifyComplete();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("filtersWithTheirRecords")
  @DisplayName("a filter lists the records that match it, and two filters those that match both")
  void aFilterListsTheRecordsThatMatch(String description, Filters filters, List<Integer> expectedRecords) {
    List<Long> recordIds = new ArrayList<>();
    recordIds.add(recordOf(ALICE, "item", "create", "succeeded", 5L, "2020-01-10"));
    recordIds.add(recordOf(HEIDI, "item", "update", "succeeded", 5L, "2020-02-10"));
    recordIds.add(recordOf(ALICE, "tag", "create", "succeeded", 6L, "2020-03-10"));
    recordIds.add(recordOf(HEIDI, "request", "read", "refused", null, "2020-04-10"));

    List<Long> expectedIds = new ArrayList<>();

    for (int expectedRecord : expectedRecords) {
      expectedIds.add(recordIds.get(expectedRecord));
    }

    StepVerifier.create(firstPage(queryOfAcme(filters), ALL))
        .assertNext(page -> assertThat(idsOf(page)).containsExactlyElementsOf(expectedIds))
        .verifyComplete();
  }

  static Stream<Arguments> filtersWithTheirRecords() {
    Instant february = Instant.parse("2020-02-10T00:00:00Z");
    Instant april = Instant.parse("2020-04-10T00:00:00Z");

    return Stream.of(
        Arguments.of("no filter", Filters.NONE, List.of(3, 2, 1, 0)),
        Arguments.of("an item", new Filters("5", null, null, null, null, null, null), List.of(1, 0)),
        Arguments.of("an id that names no item", new Filters("05", null, null, null, null, null, null), List.of()),
        Arguments.of("an actor", new Filters(null, ALICE, null, null, null, null, null), List.of(2, 0)),
        Arguments.of("a subject", new Filters(null, null, "item", null, null, null, null), List.of(1, 0)),
        Arguments.of("an action", new Filters(null, null, null, "create", null, null, null), List.of(2, 0)),
        Arguments.of("refused", new Filters(null, null, null, null, "refused", null, null), List.of(3)),
        Arguments.of("succeeded", new Filters(null, null, null, null, "succeeded", null, null), List.of(2, 1, 0)),
        Arguments.of("from a time, which is included",
            new Filters(null, null, null, null, null, february, null), List.of(3, 2, 1)),
        Arguments.of("before a time, which is not",
            new Filters(null, null, null, null, null, null, april), List.of(2, 1, 0)),
        Arguments.of("an actor and an item", new Filters("5", ALICE, null, null, null, null, null), List.of(0)));
  }

  @Test
  @DisplayName("the plain page and a later one read the company's index in its order, without a sort")
  void aPageReadsTheCompanysIndexWithoutASort() {
    seedARecordForEachMinuteOfAMonth();
    String firstPageStatement = statementOf(firstPage(everythingOfAcme(), ALL));
    String laterPageStatement =
        statementOf(pageAfter(everythingOfAcme(), new Position(Instant.parse("2020-06-20T00:00:00Z"), 1), ALL));

    for (String pageStatement : List.of(firstPageStatement, laterPageStatement)) {
      StepVerifier.create(planOf(pageStatement).zipWith(trailIndexesByMonthIndex()))
          .assertNext(planned -> assertThatThePlanReadsOnly("record_newest_first", planned.getT1(), planned.getT2()))
          .verifyComplete();
    }
  }

  @Test
  @DisplayName("a page after a record reads no month that begins after that record")
  void aLaterPageSkipsTheNewerMonths() {
    Position lastRead = new Position(Instant.parse("2020-03-20T00:00:00Z"), 1);
    String laterPageStatement = statementOf(pageAfter(everythingOfAcme(), lastRead, ALL));

    StepVerifier.create(planOf(withItsValues(laterPageStatement, lastRead)))
        .assertNext(plan -> assertThat(partitionsReadBy(plan)).as("plan %s", plan).containsExactly("first_quarter"))
        .verifyComplete();
  }

  @Test
  @DisplayName("in the order of transactions a record that commits late holds back a later one, and then both are listed")
  void aRecordThatCommitsLateIsListedBeforeALaterOne() {
    Connection lateTransaction = Objects.requireNonNull(fixtures.openConnection().block());

    try {
      Mono.from(lateTransaction.beginTransaction()).block();
      FixtureDatabase.execute(lateTransaction, RECORD_BY_HEIDI).block();
      recordBy(ALICE, ACME_ID);

      StepVerifier.create(pageByTransaction(TransactionPosition.BEFORE_EVERY_RECORD, ALL))
          .assertNext(page -> assertThat(page.getContent()).isEmpty())
          .verifyComplete();

      Mono.from(lateTransaction.commitTransaction()).block();
    } finally {
      FixtureDatabase.close(lateTransaction).block();
    }

    fixtures.awaitThatNoOpenTransactionHoldsRecordsBack();

    StepVerifier.create(pageByTransaction(TransactionPosition.BEFORE_EVERY_RECORD, ALL))
        .assertNext(page -> assertThat(page.getContent())
            .extracting(listed -> listed.auditRecord().actor())
            .containsExactly(HEIDI, ALICE))
        .verifyComplete();
  }

  @Test
  @DisplayName("a record of a transaction that began after the reading one is listed, or a cursor could pass it by")
  void aRecordYoungerThanTheReadingTransactionIsListed() {
    AuditQuery everythingByTransaction = new AuditQuery(ACME_ID, 1, Filters.NONE, Order.TRANSACTION_NUMBER);
    Mono<Slice<ListedRecord>> readingTransactionBegun = records.newestFirst(everythingOfAcme(), ALL);
    Mono<Void> youngerRecord = fixtures.sql(RECORD_BY_HEIDI).then();
    Mono<Void> youngerRecordReadable =
        Mono.fromRunnable(fixtures::awaitThatNoOpenTransactionHoldsRecordsBack)
            .subscribeOn(Schedulers.boundedElastic())
            .then();

    Mono<Slice<ListedRecord>> readAfterwards = readingTransactionBegun
        .then(youngerRecord)
        .then(youngerRecordReadable)
        .then(records.byTransactionAfter(everythingByTransaction, TransactionPosition.BEFORE_EVERY_RECORD, ALL));

    StepVerifier.create(asAcme(readAfterwards))
        .assertNext(page -> assertThat(page.getContent())
            .extracting(listed -> listed.auditRecord().actor())
            .containsExactly(HEIDI))
        .verifyComplete();
  }

  @Test
  @DisplayName("two records of one transaction are listed once each, one page after the other, the lower id first")
  void recordsOfOneTransactionAreNeitherSkippedNorRepeated() {
    long before = recordBy(ALICE, ACME_ID);
    fixtures.run("""
        insert into audit.record (company_id, actor, subject, action, item_id)
        values (1, 'sub-alice', 'item', 'create', 1), (1, 'sub-alice', 'item', 'update', 1)
        """);
    long after = recordBy(ALICE, ACME_ID);
    fixtures.awaitThatNoOpenTransactionHoldsRecordsBack();

    Mono<List<Long>> idsOnePerPage = pageByTransaction(TransactionPosition.BEFORE_EVERY_RECORD, 1)
        .expand(page -> pageByTransaction(placeOfTheLastOf(page), 1).filter(Slice::hasContent))
        .map(page -> idsOf(page).getFirst())
        .collectList();

    StepVerifier.create(idsOnePerPage)
        .assertNext(listedIds -> assertThat(listedIds).containsExactly(before, before + 1, before + 2, after))
        .verifyComplete();
  }

  @Test
  @DisplayName("a record from before the numbers has number 0 and comes first, a later one the number of its transaction")
  void recordsFromBeforeTheNumbersComeFirst() {
    long numbered = recordBy(ALICE, ACME_ID);
    long older = recordBy(ALICE, ACME_ID);
    long oldest = recordAt("'2020-02-10 12:00Z'");
    fixtures.run("update audit.record set tx_number = 0 where record_id in (%d, %d)".formatted(older, oldest));
    long storedNumber = fixtures.longSelectedBy(
        "select xmin::text::bigint from audit.record where record_id = " + numbered, Map.of());
    fixtures.awaitThatNoOpenTransactionHoldsRecordsBack();

    StepVerifier.create(pageByTransaction(TransactionPosition.BEFORE_EVERY_RECORD, ALL))
        .assertNext(page -> {
          assertThat(idsOf(page)).containsExactly(older, oldest, numbered);
          assertThat(page.getContent())
              .extracting(listed -> listed.auditRecord().transactionNumber())
              .containsExactly(0L, 0L, storedNumber);
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a page in the order of transactions reads the index made for it, without a sort")
  void aPageByTransactionReadsItsOwnIndex() {
    seedARecordForEachMinuteOfAMonth();

    String pageStatement = statementOf(pageByTransaction(TransactionPosition.BEFORE_EVERY_RECORD, ALL));

    StepVerifier.create(planOf(pageStatement).zipWith(trailIndexesByMonthIndex()))
        .assertNext(planned -> assertThatThePlanReadsOnly("record_by_transaction", planned.getT1(), planned.getT2()))
        .verifyComplete();
  }

  @Test
  @DisplayName("a page of refusals reads the index that holds only them, without a sort")
  void aPageOfRefusalsReadsTheirOwnIndex() {
    seedARecordForEachMinuteOfAMonth();
    AuditQuery refusals = queryOfAcme(new Filters(null, null, null, null, "refused", null, null));

    String refusalsStatement = statementOf(firstPage(refusals, ALL));

    StepVerifier.create(planOf(refusalsStatement).zipWith(trailIndexesByMonthIndex()))
        .assertNext(planned -> assertThatThePlanReadsOnly("record_refused", planned.getT1(), planned.getT2()))
        .verifyComplete();
  }

  @Test
  @DisplayName("a user finds what they did and what another changed about them, no refusal and nobody else's record")
  void aUserFindsWhatTheyDidAndWhatWasChangedAboutThem() {
    fixtures.run("""
        insert into app_user (company_id, sub, username, display_name) values (1, 'sub-heidi', 'heidi', 'Heidi')
        """);
    long ownAction = recordBy(ALICE, ACME_ID);
    long ownLimit = changeOfAUser(ADMINISTRATOR, "storage-limit", ALICE, "now()");
    long ownStatus = changeOfAUser(HEIDI, "user", ALICE, "now()");
    recordBy(HEIDI, ACME_ID);
    recordBy(ALICE, GLOBEX_ID);
    changeOfAUser(ADMINISTRATOR, "storage-limit", HEIDI, "now()");
    changeOfAUser(ADMINISTRATOR, "storage-limit", null, "now()");
    fixtures.run("""
        insert into audit.record (company_id, actor, subject, action, affected_subject)
        values (2, 'sub-administrator', 'user', 'update', 'sub-alice')
        """);
    recordOf(ALICE, "item", "update", "refused", 5L, "2020-04-10");
    recordOf(ALICE, "request", "read", "refused", null, "2020-04-10");

    StepVerifier.create(ownFirstPage(ownRecordsOf(ALICE), ALL))
        .assertNext(page -> {
          assertThat(idsOf(page)).containsExactly(ownStatus, ownLimit, ownAction);
          assertThat(page.hasNext()).isFalse();
          assertThat(page.getContent().getFirst().actorName()).map(ActorName::getDisplayName).contains("Heidi");
        })
        .verifyComplete();
  }

  @Test
  void anAdministratorWhoChangesTheirOwnLimitFindsItOnce() {
    long ownLimit = changeOfAUser(ADMINISTRATOR, "storage-limit", ADMINISTRATOR, "now()");
    long othersLimit = changeOfAUser(ADMINISTRATOR, "storage-limit", HEIDI, "now()");

    StepVerifier.create(ownFirstPage(ownRecordsOf(ADMINISTRATOR), ALL))
        .assertNext(page -> assertThat(idsOf(page)).containsExactly(othersLimit, ownLimit))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11})
  @DisplayName("pages of any size list the records of both kinds once each, newest first, also those of one time")
  void pagesOfOwnRecordsNeitherSkipNorRepeat(int limit) {
    List<Long> newestFirst = new ArrayList<>();
    newestFirst.addFirst(recordAt(LATE_MARCH));
    newestFirst.addFirst(recordAt(LATE_MARCH));

    for (String time : List.of(LATE_MARCH, LATE_MARCH, EARLY_APRIL, EARLY_APRIL)) {
      newestFirst.addFirst(recordAt(time));
      newestFirst.addFirst(changeOfAUser(ADMINISTRATOR, "storage-limit", ALICE, time));
    }

    Mono<List<Slice<ListedRecord>>> everyPage = ownFirstPage(ownRecordsOf(ALICE), limit)
        .expand(page -> ownPageAfter(page, limit))
        .collectList();

    StepVerifier.create(everyPage)
        .assertNext(pages -> {
          List<Long> listedIds = new ArrayList<>();

          for (Slice<ListedRecord> page : pages) {
            assertThat(page.getContent()).hasSizeBetween(1, limit);
            listedIds.addAll(idsOf(page));
          }

          assertThat(listedIds).containsExactlyElementsOf(newestFirst);
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a filter on one's own records holds for what they did and for what was changed about them")
  void aFilterHoldsForBothKindsOfOwnRecords() {
    changeOfAUser(ADMINISTRATOR, "storage-limit", ALICE, "'2020-01-10 00:00Z'");
    long limitInMarch = changeOfAUser(ADMINISTRATOR, "storage-limit", ALICE, "'2020-03-10 00:00Z'");
    long ownChangeInMarch = changeOfAUser(ALICE, "storage-limit", HEIDI, "'2020-03-11 00:00Z'");
    changeOfAUser(ADMINISTRATOR, "user", ALICE, "'2020-03-12 00:00Z'");
    recordAt("'2020-03-13 00:00Z'");
    Filters limitsSinceFebruary =
        new Filters(null, null, "storage-limit", null, null, Instant.parse("2020-02-01T00:00:00Z"), null);

    StepVerifier.create(ownFirstPage(new OwnAuditQuery(ACME_ID, 1, ALICE, limitsSinceFebruary), ALL))
        .assertNext(page -> assertThat(idsOf(page)).containsExactly(ownChangeInMarch, limitInMarch))
        .verifyComplete();
  }

  @Test
  @DisplayName("a page of one's own records reads the index by actor and the one by affected user, without a sort")
  void aPageOfOwnRecordsReadsAnIndexForEachKind() {
    seedRecordsOfManyUsers();
    Position lastRead = new Position(Instant.parse("2020-06-20T00:00:00Z"), 1);
    List<String> firstPageStatements = statementsOf(ownFirstPage(ownRecordsOf(ALICE), ALL));
    List<String> laterPageStatements =
        statementsOf(asAcme(records.ownNewestFirstAfter(ownRecordsOf(ALICE), lastRead, ALL)));

    for (List<String> pageStatements : List.of(firstPageStatements, laterPageStatements)) {
      assertThat(pageStatements).hasSize(2);

      StepVerifier.create(planOf(pageStatements.getFirst()).zipWith(trailIndexesByMonthIndex()))
          .assertNext(planned -> assertThatThePlanEntersTheFilledQuarterBy(
              "record_of_actor", "actor", planned.getT1(), planned.getT2()))
          .verifyComplete();
      StepVerifier.create(planOf(pageStatements.getLast()).zipWith(trailIndexesByMonthIndex()))
          .assertNext(planned -> assertThatThePlanEntersTheFilledQuarterBy(
              "record_of_affected_user", "affected_subject", planned.getT1(), planned.getT2()))
          .verifyComplete();
    }
  }

  // Each of 100 users acts equally often; every hundredth record is an administrator's change of one of them.
  private void seedRecordsOfManyUsers() {
    fixtures.run("""
        insert into audit.record (recorded_at, company_id, actor, subject, action, affected_subject)
        select timestamptz '2020-07-01 00:00Z' - minute * interval '1 minute', 1, 'user-' || minute % 100,
               case when minute % 100 = 0 then 'storage-limit' else 'request' end, 'update',
               case when minute % 100 = 0 then 'user-' || minute / 100 % 100 end
        from generate_series(1, 40000) as minute
        """);
    fixtures.run("analyze audit.second_quarter");
  }

  private void seedARecordForEachMinuteOfAMonth() {
    fixtures.run("""
        insert into audit.record (recorded_at, company_id, actor, subject, action, outcome, problem_code)
        select recorded_at, 1 + minute % 2, 'sub-alice', 'request', 'read',
               case when minute % 100 = 0 then 'refused' else 'succeeded' end,
               case when minute % 100 = 0 then 'permission-denied' end
        from generate_series(1, 40000) as minute
        cross join lateral (select timestamptz '2020-07-01 00:00Z' - minute * interval '1 minute' as recorded_at) placed
        """);
    fixtures.run("analyze audit.second_quarter");
  }

  private String statementOf(Mono<Slice<ListedRecord>> page) {
    List<String> pageStatements = statementsOf(page);
    assertThat(pageStatements).as("the page's statement").hasSize(1);

    return pageStatements.getFirst();
  }

  private static List<String> statementsOf(Mono<Slice<ListedRecord>> page) {
    try (StatementLog statementLog = StatementLog.open()) {
      page.block();

      return statementLog.selectsOn("record");
    }
  }

  private Mono<JsonNode> planOf(String statement) {
    CallerSettings aliceOfAcme = new CallerSettings(ALICE, ACME_ID, attributesOf(ALICE), 0, false);

    return GenericPlan.of(statement, callers, aliceOfAcme);
  }

  // A generic plan knows no value and so lists every month; with its values the statement shows which it skips.
  private static String withItsValues(String laterPageStatement, Position lastRead) {
    String timeLiteral = "timestamptz '" + lastRead.recordedAt() + "'";

    return laterPageStatement
        .replace("$1", String.valueOf(ACME_ID))
        .replace("$2", timeLiteral)
        .replace("$3", timeLiteral)
        .replace("$4", String.valueOf(lastRead.recordId()));
  }

  private static List<String> partitionsReadBy(JsonNode plan) {
    List<String> partitions = new ArrayList<>();

    for (JsonNode planNode : planNodesOf(plan)) {
      String relation = planNode.path("Relation Name").asString();

      if (relation.endsWith("_quarter") || relation.startsWith("record_")) {
        partitions.add(relation);
      }
    }

    return partitions;
  }

  private Mono<Map<String, String>> trailIndexesByMonthIndex() {
    return fixtures.sql("""
            select child.relname as month_index, parent.relname as trail_index
            from pg_inherits
            join pg_class child on child.oid = pg_inherits.inhrelid
            join pg_class parent on parent.oid = pg_inherits.inhparent
            where parent.relnamespace = 'audit'::regnamespace and parent.relkind = 'I'
            """)
        .map(row -> entry(
            Objects.requireNonNull(row.get("month_index", String.class)),
            Objects.requireNonNull(row.get("trail_index", String.class))))
        .all()
        .collectMap(Map.Entry::getKey, Map.Entry::getValue);
  }

  private static void assertThatThePlanReadsOnly(String trailIndex, JsonNode plan, Map<String, String> trailIndexes) {
    Set<String> readTrailIndexes = new HashSet<>();

    for (String indexName : indexNamesOf(plan)) {
      if (trailIndexes.containsKey(indexName)) {
        readTrailIndexes.add(trailIndexes.get(indexName));
      }
    }

    assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort", "Incremental Sort");
    assertThat(readTrailIndexes).as("plan %s", plan).containsExactly(trailIndex);
  }

  // Judged by the filled quarter alone: in a month with few records the planner may take any index. The condition is
  // looked at because an index entered by the company alone would read every record of the company.
  private static void assertThatThePlanEntersTheFilledQuarterBy(
      String trailIndex, String column, JsonNode plan, Map<String, String> trailIndexes) {
    assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort", "Incremental Sort");
    assertThat(planNodesOf(plan)).as("plan %s", plan)
        .filteredOn(planNode -> "second_quarter".equals(planNode.path("Relation Name").asString()))
        .singleElement()
        .satisfies(quarterRead -> {
          assertThat(trailIndexes.get(quarterRead.path("Index Name").asString())).isEqualTo(trailIndex);
          assertThat(quarterRead.path("Index Cond").asString()).contains("(" + column + " = ");
        });
  }

  private Mono<Slice<ListedRecord>> firstPage(AuditQuery query, int limit) {
    return asAcme(records.newestFirst(query, limit));
  }

  private Mono<Slice<ListedRecord>> pageAfter(AuditQuery query, Position lastRead, int limit) {
    return asAcme(records.newestFirstAfter(query, lastRead, limit));
  }

  private Mono<Slice<ListedRecord>> pageAfterTheLastOf(Slice<ListedRecord> page, int limit) {
    AuditRecord lastRecord = page.getContent().getLast().auditRecord();
    Position lastRead = new Position(lastRecord.recordedAt(), Objects.requireNonNull(lastRecord.id()));

    return pageAfter(everythingOfAcme(), lastRead, limit);
  }

  private Mono<Slice<ListedRecord>> ownFirstPage(OwnAuditQuery query, int limit) {
    return asAcme(records.ownNewestFirst(query, limit));
  }

  private Mono<Slice<ListedRecord>> ownPageAfter(Slice<ListedRecord> page, int limit) {
    if (!page.hasNext()) {
      return Mono.empty();
    }

    AuditRecord lastRecord = page.getContent().getLast().auditRecord();
    Position lastRead = new Position(lastRecord.recordedAt(), Objects.requireNonNull(lastRecord.id()));

    return asAcme(records.ownNewestFirstAfter(ownRecordsOf(ALICE), lastRead, limit));
  }

  private Mono<Slice<ListedRecord>> pageByTransaction(TransactionPosition lastRead, int limit) {
    AuditQuery everythingByTransaction = new AuditQuery(ACME_ID, 1, Filters.NONE, Order.TRANSACTION_NUMBER);

    return asAcme(records.byTransactionAfter(everythingByTransaction, lastRead, limit));
  }

  private static TransactionPosition placeOfTheLastOf(Slice<ListedRecord> page) {
    return TransactionPosition.of(page.getContent().getLast().auditRecord());
  }

  private <T> Mono<T> asAcme(Mono<T> read) {
    return read.as(transactions::transactional)
        .contextWrite(new ActingParty(ACME_ID, "test")::actingIn);
  }

  private static AuditQuery everythingOfAcme() {
    return queryOfAcme(Filters.NONE);
  }

  private static AuditQuery queryOfAcme(Filters filters) {
    return new AuditQuery(ACME_ID, 1, filters, Order.NEWEST_FIRST);
  }

  private static OwnAuditQuery ownRecordsOf(String subject) {
    return new OwnAuditQuery(ACME_ID, 1, subject, Filters.NONE);
  }

  private static List<Long> idsOf(Slice<ListedRecord> page) {
    List<Long> recordIds = new ArrayList<>();

    for (ListedRecord listedRecord : page) {
      recordIds.add(Objects.requireNonNull(listedRecord.auditRecord().id()));
    }

    return recordIds;
  }

  private static Map<String, @Nullable Object> bothValues(@Nullable Object old, @Nullable Object current) {
    Map<String, @Nullable Object> bothValues = new HashMap<>();
    bothValues.put("old", old);
    bothValues.put("new", current);

    return bothValues;
  }

  private long recordAt(String timeSql) {
    return written(timeSql, ACME_ID, ALICE, "item", "create", "succeeded", 1L);
  }

  private long recordBy(String actor, long companyId) {
    return written("now()", companyId, actor, "item", "create", "succeeded", 1L);
  }

  private long recordOf(
      String actor, String subject, String action, String outcome, @Nullable Long itemId, String utcDay) {
    return written("'" + utcDay + " 00:00Z'", ACME_ID, actor, subject, action, outcome, itemId);
  }

  private long changeOfAUser(String administrator, String subject, @Nullable String affectedUser, String timeSql) {
    String affectedUserSql = "null";

    if (affectedUser != null) {
      affectedUserSql = "'" + affectedUser + "'";
    }

    return fixtures.longSelectedBy("""
        with written as (
          insert into audit.record (recorded_at, company_id, actor, subject, action, affected_subject)
          values (%s, 1, '%s', '%s', 'update', %s)
          returning record_id
        )
        select record_id from written
        """.formatted(timeSql, administrator, subject, affectedUserSql), Map.of());
  }

  private long written(
      String timeSql, long companyId, String actor, String subject, String action, String outcome,
      @Nullable Long itemId) {
    return fixtures.longSelectedBy("""
        with written as (
          insert into audit.record (recorded_at, company_id, actor, subject, action, outcome, problem_code, item_id)
          values (%s, %d, '%s', '%s', '%s', '%s', case when '%6$s' = 'refused' then 'permission-denied' end, %s)
          returning record_id
        )
        select record_id from written
        """.formatted(timeSql, companyId, actor, subject, action, outcome, itemId), Map.of());
  }
}

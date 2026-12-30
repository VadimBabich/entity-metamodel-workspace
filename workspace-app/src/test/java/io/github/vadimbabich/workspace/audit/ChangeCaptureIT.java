package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.SqlStates.CHANGE_WITHOUT_AN_ACTOR;
import static io.github.vadimbabich.workspace.support.SqlStates.CHECK_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Readable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;

@WorkspaceIntegrationTest
@DisplayName("Audit capture in the database")
class ChangeCaptureIT {

  private static final String MIGRATION_ACTOR = "system:migration";
  private static final String ROLE_WRITE = "3";
  private static final int BULK_ROWS = 10_000;
  private static final String INSERT_DRAFTS = """
      insert into node (company_id, parent_id, kind_rank, name, size_bytes, media_kind, user_metadata, created_by, owner)
      values (%d, %d, 0, 'drafts', 0, 0, '{}', 'sub-alice', 'sub-alice')
      returning node_id
      """;

  private static final String INSERT_VERSIONS = """
      insert into version (company_id, node_id, blob_id, size_bytes, content_type, media_kind, author)
      select %d, %d, max(blob_id), sizes.size_bytes, 'text/plain', 5, 'sub-alice'
      from blob cross join unnest(array[%s]) as sizes (size_bytes)
      group by sizes.size_bytes
      returning version_id
      """;
  private static final String INSERT_RECORD = """
      insert into audit.record (company_id, actor, subject, action, outcome, problem_code, item_id, details)
      values (%s, 'sub-alice', %s, %s, %s, %s, %s, %s)
      """;

  private static final String INSERT_RECORD_ABOUT_A_USER = """
      insert into audit.record (company_id, actor, subject, action, affected_subject, item_id)
      values (1, 'sub-alice', %s, %s, %s, %s)
      """;
  private static final String SET_LIMIT_OF_THE_COMPANY = """
      insert into company_storage (company_id, limit_bytes) values (1, %s)
      on conflict (company_id) do update set limit_bytes = excluded.limit_bytes
      """;
  private static final String SET_LIMIT_OF_HEIDI = """
      insert into user_storage (company_id, sub, limit_bytes) values (1, 'sub-heidi', %s)
      on conflict (company_id, sub) do update set limit_bytes = excluded.limit_bytes
      """;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long acme;
  private long reports;

  @BeforeEach
  void seedAFolderAndForgetHowItWasWritten() {
    reports = fixtures.seedAcmeWithFolder("reports");
    acme = fixtures.companyIdOf(ACME);

    fixtures.forgetRecordedChanges();
  }

  @Test
  void aFolderACallerCreatesIsRecordedOnceWithTheCallerAndItsColumns() {
    Long drafts = writtenAs(settingsOfAlice(), INSERT_DRAFTS.formatted(acme, reports)).block();

    JsonNode writtenColumns = json("""
        {
          "parent_id": {"old": null, "new": %d},
          "kind_rank": {"old": null, "new": 0},
          "name": {"old": null, "new": "drafts"},
          "owner": {"old": null, "new": "sub-alice"},
          "user_metadata": {"old": null, "new": {}}
        }
        """.formatted(reports));
    RecordedChange creation = new RecordedChange(
        acme, ALICE, null, "item", "create", drafts, null, writtenColumns);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(creation))
        .verifyComplete();
  }

  @Test
  void aRenameIsRecordedAsTheOldAndTheNewNameAndNothingElse() {
    String rename = "update node set name = 'accounts', modified_by = 'sub-alice' where node_id = %d returning node_id";

    writtenAs(settingsOfAlice(), rename.formatted(reports)).block();

    JsonNode bothNames = json("{\"name\": {\"old\": \"reports\", \"new\": \"accounts\"}}");
    RecordedChange renaming = new RecordedChange(
        acme, ALICE, null, "item", "update", reports, null, bothNames);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(renaming))
        .verifyComplete();
  }

  @Test
  @DisplayName("a change that was made is recorded as succeeded, with no problem code and no details")
  void aChangeIsRecordedAsSucceeded() {
    fixtures.insertChildren(reports, "kind_rank, name", "(1, 'q1.pdf')");

    assertThat(fixtures.rowsOf("audit.record")).isOne();
    assertThat(fixtures.rowsOf(
        "audit.record where outcome = 'succeeded' and problem_code is null and details = '{}'")).isOne();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
      an unknown subject                | 1    | 'folder' | 'create' | 'succeeded' | null                | null | '{}'
      an unknown action                 | 1    | 'item'   | 'move'   | 'succeeded' | null                | 7    | '{}'
      an unknown outcome                | 1    | 'item'   | 'create' | 'failed'    | null                | 7    | '{}'
      a refusal without a problem code  | 1    | 'item'   | 'read'   | 'refused'   | null                | 7    | '{}'
      a success with a problem code     | 1    | 'item'   | 'create' | 'succeeded' | 'permission-denied' | 7    | '{}'
      a change without a company        | null | 'item'   | 'create' | 'succeeded' | null                | 7    | '{}'
      a version without its file        | 1    | 'version'| 'create' | 'succeeded' | null                | null | '{}'
      a request that names an item      | 1    | 'request'| 'read'   | 'refused'   | 'permission-denied' | 7    | '{}'
      a read of the trail with an item  | 1    | 'audit'  | 'read'   | 'succeeded' | null                | 7    | '{}'
      details that are no object        | 1    | 'audit'  | 'read'   | 'succeeded' | null                | null | '[]'
      """)
  void aRecordThatContradictsItselfIsRefused(
      String description, String company, String subject, String action, String outcome, String problemCode,
      String item, String details) {
    Mono<Void> contradiction = fixtures.sql(INSERT_RECORD.formatted(
            company, subject, action, outcome, problemCode, item, details))
        .then();

    StepVerifier.create(contradiction)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
      a read of the trail               | 1 | 'audit'   | 'read'   | 'succeeded' | null                | null
      a refusal that names an item      | 1 | 'item'    | 'read'   | 'refused'   | 'item-not-found'    | 7
      a refusal that names none         | 1 | 'request' | 'create' | 'refused'   | 'permission-denied' | null
      """)
  void aRecordOfAReadOrARefusalIsAccepted(
      String description, String company, String subject, String action, String outcome, String problemCode,
      String item) {
    fixtures.run(INSERT_RECORD.formatted(company, subject, action, outcome, problemCode, item, "'{}'"));

    assertThat(fixtures.rowsOf("audit.record")).isOne();
  }

  @Test
  void theRequestTheTransactionNamesIsRecorded() {
    Map<String, String> aliceInARequest = new HashMap<>(settingsOfAlice());
    aliceInARequest.put("workspace.request_id", "4bf92f3577b34da6a3ce929d0e0e4736");

    writtenAs(aliceInARequest, INSERT_DRAFTS.formatted(acme, reports)).block();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges)
            .extracting(RecordedChange::requestId)
            .containsExactly("4bf92f3577b34da6a3ce929d0e0e4736"))
        .verifyComplete();
  }

  @Test
  @DisplayName("an update that changes no recorded column leaves no record: the modifier alone is the record's actor")
  void anUpdateThatChangesNoRecordedColumnLeavesNoRecord() {
    String touch = "update node set modified_by = 'sub-alice' where node_id = %d returning node_id";

    writtenAs(settingsOfAlice(), touch.formatted(reports)).block();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).isEmpty())
        .verifyComplete();
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      owner         | owner = 'sub-heidi'
      deleted_at    | deleted_at = now()
      content_type  | content_type = 'text/plain'
      user_metadata | user_metadata = '{"topic": "tax"}'
      parent_id     | parent_id = (select node_id from node where name = 'archive')
      """)
  void aChangeOfEachRecordedColumnIsRecordedUnderItsName(String column, String assignment) {
    fixtures.insertChildren(fixtures.rootOf(ACME), "kind_rank, name", "(0, 'archive')");
    fixtures.insertChildren(reports, "kind_rank, name", "(1, 'q1.pdf')");
    fixtures.forgetRecordedChanges();

    fixtures.run("update node set " + assignment + " where name = 'q1.pdf'");

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).hasSize(1);

          RecordedChange update = recordedChanges.getFirst();
          assertThat(update.action()).isEqualTo("update");
          assertThat(update.changes().propertyNames()).containsExactly(column);
        })
        .verifyComplete();
  }

  @Test
  void everyRowOfOneStatementIsRecorded() {
    fixtures.insertChildren(reports, "kind_rank, name", "(1, 'q1.pdf'), (1, 'q2.pdf'), (1, 'q3.pdf')");
    long firstQuarter = fixtures.idOf(ACME, "q1.pdf");
    long secondQuarter = fixtures.idOf(ACME, "q2.pdf");
    long thirdQuarter = fixtures.idOf(ACME, "q3.pdf");

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges)
            .extracting(RecordedChange::itemId)
            .containsExactlyInAnyOrder(firstQuarter, secondQuarter, thirdQuarter))
        .verifyComplete();
  }

  @Test
  void aDeletedItemIsRecordedWithWhatItWas() {
    fixtures.run("delete from node where node_id = " + reports);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).hasSize(1);

          RecordedChange removal = recordedChanges.getFirst();
          assertThat(removal.action()).isEqualTo("delete");
          assertThat(removal.itemId()).isEqualTo(reports);
          assertThat(removal.changes().path("name"))
              .isEqualTo(json("{\"old\": \"reports\", \"new\": null}"));
        })
        .verifyComplete();
  }

  @Test
  void aChangeThatIsRolledBackLeavesNoRecord() {
    Mono<Void> createdThenFailed = fixtures.sql("""
            do $$
            begin
              insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
              values (%d, %d, 0, 'drafts', 'seed', 'seed');
              raise exception 'the transaction fails after its insert';
            end
            $$
            """.formatted(acme, reports))
        .then();

    StepVerifier.create(createdThenFailed)
        .verifyError();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).isEmpty())
        .verifyComplete();
  }

  @Test
  @DisplayName("a change by the application role in a transaction that names no caller is refused and not made")
  void aChangeWithoutAnActorIsRefusedAndNotMade() {
    Map<String, String> companyWithoutACaller = Map.of("workspace.company_id", Long.toString(acme));

    StepVerifier.create(writtenAs(companyWithoutACaller, INSERT_DRAFTS.formatted(acme, reports)))
        .expectErrorSatisfies(refusedWith(CHANGE_WITHOUT_AN_ACTOR))
        .verify();

    StepVerifier.create(itemsNamed("drafts"))
        .expectNext(0L)
        .verifyComplete();
  }

  @Test
  @DisplayName("the owning role names no caller: its migrations, seeds and repairs are recorded under a system actor")
  void theOwningRolesChangeIsRecordedUnderTheMigrationActor() {
    fixtures.insertChildren(reports, "kind_rank, name", "(1, 'q1.pdf')");

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges)
            .extracting(RecordedChange::actor)
            .containsExactly(MIGRATION_ACTOR))
        .verifyComplete();
  }

  @Test
  void aPolicySetLoweredAndRemovedIsRecordedEachTimeWithItsItem() {
    fixtures.writePolicy(reports, attributesOf(HEIDI), LEVEL_READ);
    fixtures.run("update acl.access_policy set level = %d where node_id = %d".formatted(LEVEL_NONE, reports));
    fixtures.run("delete from acl.access_policy where node_id = " + reports);

    JsonNode policySet = json("""
        {"attributes": {"old": null, "new": {"sub": "sub-heidi"}}, "level": {"old": null, "new": 2}}
        """);
    JsonNode levelLowered = json("{\"level\": {\"old\": 2, \"new\": 0}}");
    JsonNode policyRemoved = json("""
        {"attributes": {"old": {"sub": "sub-heidi"}, "new": null}, "level": {"old": 0, "new": null}}
        """);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          Long policyId = recordedChanges.getFirst().policyId();

          assertThat(policyId).isNotNull();
          assertThat(recordedChanges).extracting(RecordedChange::policyId).containsOnly(policyId);
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsOnly("policy");
          assertThat(recordedChanges).extracting(RecordedChange::itemId).containsOnly(reports);
          assertThat(recordedChanges).extracting(RecordedChange::action).containsExactly("create", "update", "delete");
          assertThat(recordedChanges).extracting(RecordedChange::changes)
              .containsExactly(policySet, levelLowered, policyRemoved);
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("the owning role's truncation fires no row trigger and is still recorded")
  void theOwningRolesTruncationIsRecorded() {
    fixtures.run("truncate acl.access_policy");

    RecordedChange truncation = new RecordedChange(
        null, MIGRATION_ACTOR, null, "policy", "truncate", null, null, json("{}"));

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(truncation))
        .verifyComplete();
  }

  @Test
  @DisplayName("a truncation of the items reaches policies, tags and versions, and each table's is recorded")
  void theTruncationOfEveryAuditedTableIsRecorded() {
    fixtures.run("truncate node cascade");

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::action).containsOnly("truncate");
          assertThat(recordedChanges).extracting(RecordedChange::subject)
              .containsExactlyInAnyOrder("item", "policy", "tag", "version");
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("an added version is recorded once, with its file: the size it gives the file is no change of its own")
  void anAddedVersionIsRecordedOnceWithItsFile() {
    long notes = textFileWithoutAVersion();

    Long added = writtenAs(settingsOfAlice(), INSERT_VERSIONS.formatted(acme, notes, "7")).block();

    JsonNode writtenColumns = json("""
        {
          "version_id": {"old": null, "new": %d},
          "size_bytes": {"old": null, "new": 7},
          "content_type": {"old": null, "new": "text/plain"},
          "author": {"old": null, "new": "sub-alice"}
        }
        """.formatted(added));
    RecordedChange addition = new RecordedChange(
        acme, ALICE, null, "version", "create", notes, null, writtenColumns);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(addition))
        .verifyComplete();
  }

  @Test
  void everyVersionOfOneStatementIsRecorded() {
    long notes = textFileWithoutAVersion();

    fixtures.run(INSERT_VERSIONS.formatted(acme, notes, "7, 8, 9"));

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsOnly("version");
          assertThat(recordedChanges)
              .extracting(recordedChange -> recordedChange.changes().path("size_bytes").path("new").asInt())
              .containsExactlyInAnyOrder(7, 8, 9);
        })
        .verifyComplete();
  }

  @Test
  void aDeletedVersionIsRecordedWithWhatItWas() {
    long notes = textFileWithoutAVersion();
    fixtures.run(INSERT_VERSIONS.formatted(acme, notes, "7"));
    long deleted = fixtures.longSelectedBy("select version_id from version", Map.of());
    fixtures.forgetRecordedChanges();

    fixtures.run("delete from version");

    JsonNode formerColumns = json("""
        {
          "version_id": {"old": %d, "new": null},
          "size_bytes": {"old": 7, "new": null},
          "content_type": {"old": "text/plain", "new": null},
          "author": {"old": "sub-alice", "new": null}
        }
        """.formatted(deleted));
    RecordedChange removal = new RecordedChange(
        acme, MIGRATION_ACTOR, null, "version", "delete", notes, null, formerColumns);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(removal))
        .verifyComplete();
  }

  @Test
  void aVersionThatIsRolledBackLeavesNoRecord() {
    long notes = textFileWithoutAVersion();
    Mono<Void> addedThenRolledBack = Mono.usingWhen(
        fixtures.openConnection(),
        session -> Mono.from(session.beginTransaction())
            .then(FixtureDatabase.execute(session, INSERT_VERSIONS.formatted(acme, notes, "7")))
            .then(Mono.from(session.rollbackTransaction())),
        FixtureDatabase::close);

    StepVerifier.create(addedThenRolledBack)
        .verifyComplete();

    assertThat(fixtures.rowsOf("version")).isZero();
    assertThat(fixtures.rowsOf("audit.record")).isZero();
  }

  @Test
  @DisplayName("a change in a month that has no partition fails: no change is committed without its record")
  void aChangeWhoseRecordCannotBeWrittenFails() {
    Mono<Void> createdWithoutThisMonthsPartition = fixtures.sql("""
            do $$
            begin
              execute format('alter table audit.record detach partition audit.%%I',
                             'record_' || to_char(now() at time zone 'UTC', 'YYYY_MM'));
              insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
              values (%d, %d, 0, 'drafts', 'seed', 'seed');
            end
            $$
            """.formatted(acme, reports))
        .then();

    StepVerifier.create(createdWithoutThisMonthsPartition)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();

    StepVerifier.create(itemsNamed("drafts"))
        .expectNext(0L)
        .verifyComplete();
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      update node set owner = 'sub-heidi' where node_id = %1$d | update node set owner = 'sub-heidi' where parent_id = %1$d
      update acl.access_policy set level = 1 where level = 4   | update acl.access_policy set level = 1 where node_id = %1$d
      """)
  @DisplayName("a bulk update is recorded within seconds in a session that updated a single row before")
  void aBulkUpdateStaysFastInASessionThatUpdatedOneRowBefore(String singleRowUpdate, String bulkUpdate) {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select %d, %d, 1, 'file-' || file_number, 'seed', 'seed' from generate_series(1, %d) file_number
        """.formatted(acme, reports, BULK_ROWS));
    fixtures.run("""
        insert into acl.access_policy (company_id, node_id, attributes, level)
        select %d, %d, jsonb_build_object('team', team_number), 2 from generate_series(1, %d) team_number
        """.formatted(acme, reports, BULK_ROWS));
    fixtures.forgetRecordedChanges();

    Mono<Void> bulkUpdateInAWarmedSession = Mono.usingWhen(
        fixtures.openConnection(),
        session -> FixtureDatabase.execute(session, "set statement_timeout = '5s'")
            .then(FixtureDatabase.execute(session, singleRowUpdate.formatted(reports)))
            .then(FixtureDatabase.execute(session, bulkUpdate.formatted(reports))),
        FixtureDatabase::close);

    StepVerifier.create(bulkUpdateInAWarmedSession)
        .verifyComplete();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).hasSize(BULK_ROWS + 1))
        .verifyComplete();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
      a status without its user | 'user' | 'update' | null        | null
      an item with a user       | 'item' | 'update' | 'sub-heidi' | 7
      """)
  void aRecordThatNamesAnAffectedUserWhereItMustNotOrNoneWhereItMustIsRefused(
      String description, String subject, String action, String affectedSubject, String item) {
    Mono<Void> contradiction = fixtures.sql(INSERT_RECORD_ABOUT_A_USER.formatted(
            subject, action, affectedSubject, item))
        .then();

    StepVerifier.create(contradiction)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @ParameterizedTest(name = "of {0}")
  @MethodSource("limitsWithTheUserTheyAffect")
  @DisplayName("a limit is recorded when it is set, changed and returned to the default, and not when it is repeated")
  void aLimitIsRecordedEachTimeItsValueChanges(
      String description, String setLimit, @Nullable String affectedSubject) {
    for (String limitBytes : List.of("null", "7", "7", "9", "null", "null", "0")) {
      fixtures.run(setLimit.formatted(limitBytes));
    }

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(
            limitChange(affectedSubject, "null", "7"),
            limitChange(affectedSubject, "7", "9"),
            limitChange(affectedSubject, "9", "null"),
            limitChange(affectedSubject, "null", "0")))
        .verifyComplete();
  }

  static Stream<Arguments> limitsWithTheUserTheyAffect() {
    return Stream.of(
        Arguments.of("the company", SET_LIMIT_OF_THE_COMPANY, null),
        Arguments.of("a user", SET_LIMIT_OF_HEIDI, HEIDI));
  }

  @Test
  @DisplayName("a limit that comes with the counter's row is recorded")
  void aLimitThatComesWithTheRowIsRecorded() {
    fixtures.run(SET_LIMIT_OF_THE_COMPANY.formatted("7"));
    fixtures.run(SET_LIMIT_OF_HEIDI.formatted("7"));

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(
            limitChange(null, "null", "7"),
            limitChange(HEIDI, "null", "7")))
        .verifyComplete();
  }

  @Test
  @DisplayName("a charge that makes the counters, one that adds to them, a release and a repair change no limit")
  void aChangeOfTheBytesUsedIsNoChangeOfALimit() {
    long notes = textFileWithoutAVersion();

    fixtures.run(INSERT_VERSIONS.formatted(acme, notes, "7"));
    fixtures.run(INSERT_VERSIONS.formatted(acme, notes, "8"));
    fixtures.run("delete from version where size_bytes = 7");
    fixtures.run("update company_storage set used_bytes = 1");
    fixtures.run("delete from user_storage");
    fixtures.run("select repair_storage_counters(1)");

    assertThat(fixtures.rowsOf("company_storage where used_bytes = 8")).isOne();
    assertThat(fixtures.rowsOf("user_storage where used_bytes = 8")).isOne();
    assertThat(fixtures.rowsOf("audit.record where subject = 'storage-limit'")).isZero();
  }

  @Test
  @DisplayName("a user's status is recorded when they are marked inactive and active again, and not when it is repeated")
  void aStatusIsRecordedEachTimeItChanges() {
    String markedOnce = FixtureDatabase.markingInactive(HEIDI, "administrator") + " on conflict do nothing";
    String unmarked = "delete from inactive_user where sub = 'sub-heidi'";

    for (String statusChange : List.of(unmarked, markedOnce, markedOnce, unmarked, unmarked)) {
      fixtures.run(statusChange);
    }

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(
            new RecordedChange(acme, MIGRATION_ACTOR, null, "user", "update", null, null, HEIDI,
                json("{\"inactive\": {\"old\": false, \"new\": true}}")),
            new RecordedChange(acme, MIGRATION_ACTOR, null, "user", "update", null, null, HEIDI,
                json("{\"inactive\": {\"old\": true, \"new\": false}}"))))
        .verifyComplete();
  }

  @ParameterizedTest
  @CsvSource({"company_storage, storage-limit", "user_storage, storage-limit", "inactive_user, user"})
  void theTruncationOfATableOfAdministratorActionsIsRecorded(String table, String subject) {
    fixtures.run("truncate " + table);

    RecordedChange truncation = new RecordedChange(
        null, MIGRATION_ACTOR, null, subject, "truncate", null, null, json("{}"));

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(truncation))
        .verifyComplete();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', textBlock = """
      company_storage where limit_bytes = 9 | insert into company_storage (company_id, limit_bytes) values (1, 9) returning company_id
      user_storage where limit_bytes = 9    | update user_storage set limit_bytes = 9 returning company_id
      inactive_user where sub = 'sub-heidi' | insert into inactive_user (company_id, sub, marked_by) values (1, 'sub-heidi', 'x') returning company_id
      """)
  @DisplayName("a limit or a status whose record cannot be written is not changed")
  void anAdministratorsChangeWhoseRecordCannotBeWrittenFails(String changedRows, String change) {
    fixtures.run("insert into user_storage (company_id, sub) values (1, 'sub-heidi')");
    Map<String, String> companyWithoutACaller = Map.of("workspace.company_id", Long.toString(acme));

    StepVerifier.create(writtenAs(companyWithoutACaller, change))
        .expectErrorSatisfies(refusedWith(CHANGE_WITHOUT_AN_ACTOR))
        .verify();

    assertThat(fixtures.rowsOf(changedRows)).isZero();
  }

  private long textFileWithoutAVersion() {
    fixtures.insertChildren(
        reports, "kind_rank, name, media_kind, content_type", "(1, 'notes.txt', 5, 'text/plain')");
    fixtures.run("insert into blob (company_id, storage_key) values (%d, 'acme/notes/1')".formatted(acme));
    fixtures.forgetRecordedChanges();

    return fixtures.idOf(ACME, "notes.txt");
  }

  private RecordedChange limitChange(@Nullable String affectedSubject, String oldLimit, String newLimit) {
    JsonNode bothLimits = json("{\"limit_bytes\": {\"old\": %s, \"new\": %s}}".formatted(oldLimit, newLimit));

    return new RecordedChange(
        acme, MIGRATION_ACTOR, null, "storage-limit", "update", null, null, affectedSubject, bothLimits);
  }

  private Map<String, String> settingsOfAlice() {
    return CallerDatabase.settingsOf(ALICE, acme, attributesOf(ALICE), ROLE_WRITE);
  }

  // single, not next: cancelling after the first row would roll the caller's transaction back.
  private Mono<Long> writtenAs(Map<String, String> settings, String statementReturningAnId) {
    return callers.readWithSettings(settings, statementReturningAnId, ChangeCaptureIT::firstNumberIn)
        .single();
  }

  private Mono<Long> itemsNamed(String name) {
    return fixtures.sql("select count(*) from node where name = :name")
        .bind("name", name)
        .map(ChangeCaptureIT::firstNumberIn)
        .one();
  }

  private static Long firstNumberIn(Readable row) {
    return Objects.requireNonNull(row.get(0, Long.class));
  }
}

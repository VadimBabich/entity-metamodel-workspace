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
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

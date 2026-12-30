package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.SqlStates.INVALID_PARAMETER_VALUE;
import static io.github.vadimbabich.workspace.support.SqlStates.LOCK_NOT_AVAILABLE;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedRefusal;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("audit.record_refusal")
class RefusalRecordIT {

  private static final long ACME_ID = 1;
  private static final long MISSING_ITEM = 999_999;
  private static final String NOT_FOUND = "item-not-found";
  private static final String DENIED = "permission-denied";
  private static final String QUOTA = "quota-exceeded";
  private static final boolean LIVE = false;
  private static final Map<String, String> NO_SETTINGS = Map.of();
  private static final Duration LONGEST_WAIT_FOR_THE_REFUSAL = Duration.ofSeconds(10);

  @Autowired
  CallerDatabase callers;

  @Autowired
  FixtureDatabase fixtures;

  @BeforeEach
  void seedVisibleAndHiddenItems() {
    fixtures.seedAcme();
    fixtures.insertGlobex();
    long root = fixtures.rootOf(ACME);
    fixtures.insertChildren(root, "kind_rank, name", """
        (0, 'visible'), (0, 'visible in the trash'), (0, 'hidden'), (0, 'hidden in the trash'), (0, 'trashed folder')
        """);
    fixtures.insertChildren(
        fixtures.idOf(ACME, "trashed folder"), "kind_rank, name", "(1, 'hidden below a trashed folder')");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 0, 'of another company', 'seed', 'seed')
        """.formatted(fixtures.rootOf(GLOBEX)));

    hide("hidden");
    hide("hidden in the trash");
    hide("hidden below a trashed folder");
    fixtures.trash(fixtures.idOf(ACME, "visible in the trash"));
    fixtures.trash(fixtures.idOf(ACME, "hidden in the trash"));
    fixtures.trash(fixtures.idOf(ACME, "trashed folder"));
    fixtures.forgetRecordedChanges();
  }

  @ParameterizedTest(name = "{0}, working on trashed items: {1}")
  @CsvSource({
      "hidden, false",
      "hidden in the trash, true",
      "hidden below a trashed folder, true"})
  @DisplayName("a 404 that hides an item in the state the operation works on is recorded with the item")
  void aNotFoundThatHidesAnItemIsRecorded(String itemName, boolean trashed) {
    long hiddenItem = fixtures.idOf(ACME, itemName);

    record(settingsOfAlice(), new Call(NOT_FOUND, hiddenItem, trashed));

    assertThat(RecordedRefusal.allIn(fixtures)).containsExactly(new RecordedRefusal(
        ACME_ID, ALICE, "request-of-the-transaction", "item", "read", hiddenItem, NOT_FOUND, json("{}")));
  }

  @ParameterizedTest(name = "{0}, working on trashed items: {1}")
  @CsvSource({
      "hidden, true",
      "hidden in the trash, false",
      "hidden below a trashed folder, false",
      "visible, false",
      "visible in the trash, true"})
  @DisplayName("a 404 for an item in the other state, or for one the caller may see, is not recorded")
  void aNotFoundThatHidesNothingIsNotRecorded(String itemName, boolean trashed) {
    record(settingsOfAlice(), new Call(NOT_FOUND, fixtures.idOf(ACME, itemName), trashed));

    assertThat(RecordedRefusal.allIn(fixtures)).isEmpty();
  }

  @Test
  @DisplayName("a 404 for a missing item, another company's item or no item at all is not recorded")
  void aNotFoundForNoItemOfTheCompanyIsNotRecorded() {
    record(settingsOfAlice(), new Call(NOT_FOUND, MISSING_ITEM, LIVE));
    record(settingsOfAlice(), new Call(NOT_FOUND, fixtures.idOf(GLOBEX, "of another company"), LIVE));
    record(settingsOfAlice(), new Call(NOT_FOUND, null, LIVE));

    assertThat(RecordedRefusal.allIn(fixtures)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {DENIED, QUOTA})
  @DisplayName("a 403 is recorded with its item, live or trashed, and with its details")
  void aRefusedPermissionOrQuotaIsRecordedWithItsItem(String problemCode) {
    long visible = fixtures.idOf(ACME, "visible");
    long trashed = fixtures.idOf(ACME, "visible in the trash");

    record(settingsOfAlice(), new Call(problemCode, visible, LIVE));
    record(settingsOfAlice(), new Call(problemCode, trashed, LIVE).withDetails("{\"scope\": \"user\"}"));

    assertThat(RecordedRefusal.allIn(fixtures)).containsExactly(
        new RecordedRefusal(
            ACME_ID, ALICE, "request-of-the-transaction", "item", "read", visible, problemCode, json("{}")),
        new RecordedRefusal(
            ACME_ID, ALICE, "request-of-the-transaction", "item", "read", trashed, problemCode,
            json("{\"scope\": \"user\"}")));
  }

  @Test
  @DisplayName("a 403 whose id is no item of the company is recorded as a request, without the id")
  void aForeignOrMissingIdIsNotStored() {
    record(settingsOfAlice(), new Call(DENIED, MISSING_ITEM, LIVE));
    record(settingsOfAlice(), new Call(DENIED, fixtures.idOf(GLOBEX, "of another company"), LIVE));
    record(settingsOfAlice(), new Call(DENIED, null, LIVE));

    assertThat(RecordedRefusal.allIn(fixtures)).hasSize(3).containsOnly(new RecordedRefusal(
        ACME_ID, ALICE, "request-of-the-transaction", "request", "read", null, DENIED, json("{}")));
  }

  @Test
  @DisplayName("without settings the organization, subject and request of the arguments count, and no user row is made")
  void withoutSettingsTheArgumentsCount() {
    long visible = fixtures.idOf(ACME, "visible");

    record(NO_SETTINGS, new Call(DENIED, visible, LIVE).inOrganization(ACME));

    assertThat(RecordedRefusal.allIn(fixtures)).containsExactly(new RecordedRefusal(
        ACME_ID, HEIDI, "request-of-the-argument", "item", "read", visible, DENIED, json("{}")));
    assertThat(fixtures.rowsOf("app_user")).isZero();
  }

  @Test
  void withoutSettingsAnUnknownOrganizationRecordsNothing() {
    record(NO_SETTINGS, new Call(DENIED, fixtures.idOf(ACME, "visible"), LIVE).inOrganization("nobody"));

    assertThat(RecordedRefusal.allIn(fixtures)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"'name-taken'", "null"})
  @DisplayName("a problem that is no refusal, or none, is an error")
  void anotherProblemIsAnError(String problemCodeLiteral) {
    Flux<String> call = callers.readWithSettings(settingsOfAlice(), """
        select audit.record_refusal(%s, 'read', null, false, '{}', null, 'acme', 'sub-heidi')::text
        """.formatted(problemCodeLiteral), _ -> "recorded");

    StepVerifier.create(call)
        .expectErrorSatisfies(refusedWith(INVALID_PARAMETER_VALUE))
        .verify();
  }

  @Test
  @DisplayName("the record's transaction commits without waiting for the disk")
  void theCommitDoesNotWaitForTheDisk() {
    String call = new Call(DENIED, null, LIVE).asSql();
    Flux<String> settingAfterTheCall = callers.readWithSettings(settingsOfAlice(), """
        with recorded as materialized (%s)
        select current_setting('synchronous_commit') from recorded
        """.formatted(call), row -> Objects.requireNonNull(row.get(0, String.class)));

    StepVerifier.create(settingAfterTheCall)
        .expectNext("off")
        .verifyComplete();
  }

  @Test
  @DisplayName("a record that waits for a lock gives up in the database, so that its connection is free again")
  void aRecordBehindALockIsGivenUpByTheDatabase() {
    String call = new Call(DENIED, null, LIVE).asSql();
    Flux<String> recordedBehindTheLock = Flux.usingWhen(
        fixtures.openConnection(),
        other -> Mono.from(other.beginTransaction())
            .then(FixtureDatabase.execute(other, "lock table audit.record in access exclusive mode"))
            .thenMany(callers.readWithSettings(settingsOfAlice(), call, _ -> "recorded")),
        FixtureDatabase::close);

    StepVerifier.create(recordedBehindTheLock)
        .expectErrorSatisfies(refusedWith(LOCK_NOT_AVAILABLE))
        .verify(LONGEST_WAIT_FOR_THE_REFUSAL);
  }

  private void hide(String itemName) {
    fixtures.writePolicy(fixtures.idOf(ACME, itemName), EVERYONE, LEVEL_NONE);
  }

  private void record(Map<String, String> settings, Call call) {
    StepVerifier.create(callers.readWithSettings(settings, call.asSql(), _ -> "called"))
        .expectNext("called")
        .verifyComplete();
  }

  private static Map<String, String> settingsOfAlice() {
    Map<String, String> settings =
        new HashMap<>(CallerDatabase.settingsOf(ALICE, ACME_ID, attributesOf(ALICE), "5"));

    settings.put("workspace.request_id", "request-of-the-transaction");

    return settings;
  }

  /** Its organization, subject and request differ from the settings', so a record shows which of them counted. */
  private record Call(
      String problemCode, @Nullable Long itemId, boolean trashed, String details, String organization) {

    private Call(String problemCode, @Nullable Long itemId, boolean trashed) {
      this(problemCode, itemId, trashed, "{}", GLOBEX);
    }

    private Call withDetails(String otherDetails) {
      return new Call(problemCode, itemId, trashed, otherDetails, organization);
    }

    private Call inOrganization(String otherOrganization) {
      return new Call(problemCode, itemId, trashed, details, otherOrganization);
    }

    private String asSql() {
      return """
          select audit.record_refusal('%s', 'read', %s, %s, '%s', 'request-of-the-argument', '%s', '%s')::text
          """.formatted(problemCode, itemId, trashed, details, organization, HEIDI);
    }
  }
}

package io.github.vadimbabich.workspace.quotas;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.limitingUserStorage;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.ListingRequests.COMPANY_STORAGE_LIMIT;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STORAGE_LIMIT_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.QUOTA_EXCEEDED;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeAdministrator;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.StorageState;
import io.github.vadimbabich.workspace.contract.model.StorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("A storage limit the administrator sets")
class StorageLimitIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;
  private static final long COMPANY_DEFAULT = 10L << 30;
  private static final long USER_DEFAULT = 1L << 30;
  private static final long LARGEST_LIMIT = 9_007_199_254_740_991L;
  private static final String FEDERATED_SUBJECT = "f:5d3c0c1e-ldap:w.burke@example.org";
  private static final String SECOND_ADMINISTRATOR = "sub-second-administrator";
  private static final String TRASH_UNREADABLE = "lock table node in access exclusive mode";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;

  @BeforeEach
  void seedAFileInOneOfTwoCompanies() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.txt')");
    report = fixtures.idOf(ACME, "report.txt");
    fixtures.insertGlobex();
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/shared')");
  }

  @Test
  @DisplayName("of the company: raised, it lets the next upload through; lowered, it refuses one and allows a delete")
  void aLimitOfTheCompanyHoldsFromTheNextUploadOn() {
    fixtures.run(versionBy(ALICE, report, 100));
    fixtures.limitCompanyStorage(ACME_ID, 100);
    expectProblem(upload("before.txt"), HttpStatus.FORBIDDEN, QUOTA_EXCEEDED);

    assertThat(companyLimitSet("1000")).isEqualTo(new StorageUsage(1_000L, 100L, 900L, 0L, StorageState.NORMAL));
    upload("raised.txt").expectStatus().isCreated();

    assertThat(companyLimitSet("50")).isEqualTo(new StorageUsage(50L, 101L, 0L, 0L, StorageState.EXCEEDED));
    expectProblem(upload("lowered.txt"), HttpStatus.FORBIDDEN, QUOTA_EXCEEDED);
    expectDeletedForGood(fixtures.idOf(ACME, "raised.txt"));
  }

  @Test
  @DisplayName("of a user: raised, it lets the next upload through; lowered, it refuses one and allows a delete")
  void aLimitOfAUserHoldsFromTheNextUploadOn() {
    fixtures.run(versionBy(ALICE, report, 100));
    fixtures.limitUserStorage(ACME_ID, ALICE, 100);
    expectProblem(upload("before.txt"), HttpStatus.FORBIDDEN, QUOTA_EXCEEDED);

    assertThat(userLimitSet(ALICE, "1000").getUsage())
        .isEqualTo(new StorageUsage(1_000L, 100L, 900L, 0L, StorageState.NORMAL));
    upload("raised.txt").expectStatus().isCreated();

    assertThat(userLimitSet(ALICE, "50").getUsage())
        .isEqualTo(new StorageUsage(50L, 101L, 0L, 0L, StorageState.EXCEEDED));
    expectProblem(upload("lowered.txt"), HttpStatus.FORBIDDEN, QUOTA_EXCEEDED);
    expectDeletedForGood(fixtures.idOf(ACME, "raised.txt"));
  }

  @Test
  @DisplayName("is the default again with null, also where none was set")
  void nullReturnsToTheDefault() {
    assertThat(companyLimitSet("null")).isEqualTo(unusedOf(COMPANY_DEFAULT));
    assertThat(userLimitSet(ALICE, "null").getUsage()).isEqualTo(unusedOf(USER_DEFAULT));

    companyLimitSet("7");
    userLimitSet(ALICE, "7");

    assertThat(companyLimitSet("null")).isEqualTo(unusedOf(COMPANY_DEFAULT));
    assertThat(userLimitSet(ALICE, "null").getUsage()).isEqualTo(unusedOf(USER_DEFAULT));
    assertThat(fixtures.rowsOf("company_storage where limit_bytes is null")).isOne();
    assertThat(fixtures.rowsOf("user_storage where limit_bytes is null")).isOne();
  }

  @ParameterizedTest
  @ValueSource(longs = {0, LARGEST_LIMIT})
  void takesTheSmallestAndTheLargestNumber(long limitBytes) {
    assertThat(companyLimitSet(String.valueOf(limitBytes)).getLimitBytes()).isEqualTo(limitBytes);
    assertThat(userLimitSet(ALICE, String.valueOf(limitBytes)).getUsage().getLimitBytes()).isEqualTo(limitBytes);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "",
      "{}",
      "[]",
      "{\"limitBytes\": -1}",
      "{\"limitBytes\": 9007199254740992}",
      "{\"limitBytes\": 99999999999999999999}",
      "{\"limitBytes\": 10.5}",
      "{\"limitBytes\": \"\"}",
      "{\"limitBytes\": \"1000\"}",
      "{\"limitBytes\": \"much\"}",
      "{\"limitBytes\": true}",
      "{\"limitBytes\": 1000, \"usedBytes\": 0}",
      "{\"limitBytes\": 1000"})
  @DisplayName("of the company is refused from a body off the schema, which changes nothing")
  void aCompanyBodyOffTheSchemaIsRefused(String body) {
    fixtures.limitCompanyStorage(ACME_ID, 5);

    expectProblem(companyLimitChange(body), HttpStatus.BAD_REQUEST, INVALID_REQUEST);

    assertThat(fixtures.rowsOf("company_storage where limit_bytes = 5 and changed_by is null")).isOne();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "",
      "{\"subject\": \"sub-alice\"}",
      "{\"limitBytes\": 1000}",
      "{\"subject\": null, \"limitBytes\": 1000}",
      "{\"subject\": \"\", \"limitBytes\": 1000}",
      "{\"subject\": \"sub\\u0000alice\", \"limitBytes\": 1000}",
      "{\"subject\": \"sub-alice\", \"limitBytes\": -1}",
      "{\"subject\": \"sub-alice\", \"limitBytes\": 9007199254740992}",
      "{\"subject\": \"sub-alice\", \"limitBytes\": \"1000\"}",
      "{\"subject\": \"sub-alice\", \"limitBytes\": 1000, \"reason\": \"left\"}"})
  @DisplayName("of a user is refused from a body off the schema, which changes nothing")
  void aUserBodyOffTheSchemaIsRefused(String body) {
    fixtures.limitUserStorage(ACME_ID, ALICE, 5);

    expectProblem(userLimitChange(body), HttpStatus.BAD_REQUEST, INVALID_REQUEST);

    assertThat(fixtures.rowsOf("user_storage")).isOne();
    assertThat(fixtures.rowsOf("user_storage where limit_bytes = 5 and changed_by is null")).isOne();
  }

  @Test
  void aBodyThatIsNotJsonByItsMediaTypeIsRefused() {
    client.mutateWith(acmeAdministrator()).put().uri(COMPANY_STORAGE_LIMIT)
        .contentType(MediaType.TEXT_PLAIN)
        .bodyValue("1000")
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
  }

  @Test
  @DisplayName("records who set it and when, on a new row and on one a charge created")
  void recordsWhoSetItAndWhen() {
    fixtures.run(versionBy(ALICE, report, 100));

    companyLimitSet("1000");
    userLimitSet(ALICE, "1000");
    userLimitSet(HEIDI, "1000");

    String setByTheAdministrator =
        " where limit_bytes = 1000 and changed_by = '%s' and changed_at > now() - interval '1 minute'"
            .formatted(ADMINISTRATOR);
    assertThat(fixtures.rowsOf("company_storage" + setByTheAdministrator)).isOne();
    assertThat(fixtures.rowsOf("user_storage" + setByTheAdministrator)).isEqualTo(2);
  }

  @Test
  @DisplayName("is recorded once for each new value, under who set it; the same value sent by another leaves no record")
  void eachNewValueIsRecordedOnce() {
    JwtMutator secondAdministrator = holdingOnly(memberOf(ACME, SECOND_ADMINISTRATOR), ADMINISTRATOR_ROLE);
    fixtures.forgetRecordedChanges();

    companyLimitSet("1000");
    userLimitSet(HEIDI, "1000");
    companyLimitChangeBy(secondAdministrator, "{\"limitBytes\": 1000}").expectStatus().isOk();
    userLimitChangeBy(secondAdministrator, userChange(HEIDI, "1000")).expectStatus().isOk();
    userLimitChangeBy(secondAdministrator, userChange(HEIDI, "null")).expectStatus().isOk();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsOnly("storage-limit");
          assertThat(recordedChanges).extracting(RecordedChange::companyId).containsOnly(ACME_ID);
          assertThat(recordedChanges).extracting(RecordedChange::requestId).doesNotContainNull();
          assertThat(recordedChanges).extracting(RecordedChange::affectedSubject).containsExactly(null, HEIDI, HEIDI);
          assertThat(recordedChanges).extracting(RecordedChange::actor)
              .containsExactly(ADMINISTRATOR, ADMINISTRATOR, SECOND_ADMINISTRATOR);
          assertThat(recordedChanges).extracting(RecordedChange::changes).containsExactly(
              json("{\"limit_bytes\": {\"old\": null, \"new\": 1000}}"),
              json("{\"limit_bytes\": {\"old\": null, \"new\": 1000}}"),
              json("{\"limit_bytes\": {\"old\": 1000, \"new\": null}}"));
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("is not what an upload changes: the one that makes the counters and the next leave no record of a limit")
  void anUploadLeavesNoRecordOfALimit() {
    fixtures.forgetRecordedChanges();

    upload("first.txt").expectStatus().isCreated();
    upload("second.txt").expectStatus().isCreated();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).extracting(RecordedChange::subject)
            .containsExactlyInAnyOrder("item", "version", "item", "version"))
        .verifyComplete();
  }

  @Test
  @DisplayName("of the company is set, and answered 200, though another first change made the row meanwhile: one row")
  void twoFirstChangesOfTheCompanyLeaveOneRow() {
    String changeOfTheOther = "insert into company_storage (company_id, limit_bytes, changed_by) values (1, 7, 'other')";

    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherCommitted(
        changeOfTheOther, () -> statusOf(companyLimitChange("{\"limitBytes\": 1000}")));

    expectAnswer(answer, HttpStatus.OK);
    assertThat(fixtures.rowsOf("company_storage")).isOne();
    assertThat(fixtures.rowsOf("company_storage where limit_bytes = 1000 and changed_by = '%s'"
        .formatted(ADMINISTRATOR))).isOne();
  }

  @Test
  @DisplayName("of a user is set, and answered 200, though another first change made the row meanwhile: one row")
  void twoFirstChangesOfAUserLeaveOneRow() {
    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherCommitted(
        limitingUserStorage(ACME_ID, ALICE, 7), () -> statusOf(userLimitChange(userChange(ALICE, "1000"))));

    expectAnswer(answer, HttpStatus.OK);
    assertThat(fixtures.rowsOf("user_storage")).isOne();
    assertThat(fixtures.rowsOf("user_storage where limit_bytes = 1000 and changed_by = '%s'"
        .formatted(ADMINISTRATOR))).isOne();
  }

  @Test
  @DisplayName("of the company is set beside a first charge that makes the same row, and the charge is kept")
  void aFirstChangeOfTheCompanyThatMeetsAChargeKeepsBoth() {
    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherCommitted(
        firedCharge(), () -> statusOf(companyLimitChange("{\"limitBytes\": 1000}")));

    expectAnswer(answer, HttpStatus.OK);
    assertThat(fixtures.rowsOf("company_storage where limit_bytes = 1000 and used_bytes = 100")).isOne();
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("of a user is set beside a first charge that makes the same row, and the charge is kept")
  void aFirstChangeOfAUserThatMeetsAChargeKeepsBoth() {
    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherCommitted(
        firedCharge(), () -> statusOf(userLimitChange(userChange(ALICE, "1000"))));

    expectAnswer(answer, HttpStatus.OK);
    assertThat(fixtures.rowsOf("user_storage where limit_bytes = 1000 and used_bytes = 100")).isOne();
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("of the company is committed before its figures are read, which takes as long as the trash is large")
  void aLimitOfTheCompanyDoesNotWaitForItsFigures() {
    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherRolledBack(
        TRASH_UNREADABLE,
        committed("company_storage where limit_bytes = 1000"),
        () -> statusOf(companyLimitChange("{\"limitBytes\": 1000}")));

    expectAnswer(answer, HttpStatus.OK);
  }

  @Test
  @DisplayName("of a user is committed before their figures are read, which takes as long as the trash is large")
  void aLimitOfAUserDoesNotWaitForTheirFigures() {
    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherRolledBack(
        TRASH_UNREADABLE,
        committed("user_storage where limit_bytes = 1000"),
        () -> statusOf(userLimitChange(userChange(ALICE, "1000"))));

    expectAnswer(answer, HttpStatus.OK);
  }

  @ParameterizedTest
  @ValueSource(strings = {HEIDI, FEDERATED_SUBJECT, "team/alice"})
  @DisplayName("is set for a subject that never signed in, also one with a slash, which no path segment carries")
  void isSetForASubjectThatNeverSignedIn(String subject) {
    assertThat(userLimitSet(subject, "1000")).isEqualTo(new UserStorageUsage(new Actor(subject), unusedOf(1_000)));

    assertThat(fixtures.rowsOf("user_storage where sub = '%s' and limit_bytes = 1000".formatted(subject))).isOne();
    assertThat(fixtures.rowsOf("app_user where sub = '%s'".formatted(subject))).isZero();
  }

  @Test
  void leavesAnotherCompanyAsItWas() {
    fixtures.limitCompanyStorage(GLOBEX_ID, 5);
    fixtures.limitUserStorage(GLOBEX_ID, ALICE, 5);

    companyLimitSet("1000");
    userLimitSet(ALICE, "1000");

    assertThat(fixtures.rowsOf("company_storage where company_id = 2 and limit_bytes = 5")).isOne();
    assertThat(fixtures.rowsOf("user_storage where company_id = 2 and limit_bytes = 5")).isOne();
  }

  @Test
  void ofOneUserLeavesTheOthersAsTheyWere() {
    fixtures.limitUserStorage(ACME_ID, HEIDI, 5);

    userLimitSet(ALICE, "1000");

    assertThat(fixtures.rowsOf("user_storage where sub = '%s' and limit_bytes = 5".formatted(HEIDI))).isOne();
  }

  /** Fired at once: a charge that waits for its commit holds no row yet, so a change would not meet it. */
  private String firedCharge() {
    return versionBy(ALICE, report, 100) + "; set constraints all immediate";
  }

  private Mono<Void> committed(String tableAndCondition) {
    return fixtures.sql("select count(*) from " + tableAndCondition)
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one()
        .doOnNext(committedRows -> assertThat(committedRows).as(tableAndCondition).isOne())
        .then();
  }

  private StorageUsage companyLimitSet(String limitBytes) {
    StorageUsage usage = companyLimitChange("{\"limitBytes\": %s}".formatted(limitBytes))
        .expectStatus().isOk()
        .expectBody(StorageUsage.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(usage);
  }

  private UserStorageUsage userLimitSet(String subject, String limitBytes) {
    UserStorageUsage usage = userLimitChange(userChange(subject, limitBytes))
        .expectStatus().isOk()
        .expectBody(UserStorageUsage.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(usage);
  }

  private WebTestClient.ResponseSpec companyLimitChange(String body) {
    return companyLimitChangeBy(acmeAdministrator(), body);
  }

  private WebTestClient.ResponseSpec companyLimitChangeBy(JwtMutator administrator, String body) {
    return client.mutateWith(administrator).put().uri(COMPANY_STORAGE_LIMIT)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange();
  }

  private WebTestClient.ResponseSpec userLimitChange(String body) {
    return userLimitChangeBy(acmeAdministrator(), body);
  }

  private WebTestClient.ResponseSpec userLimitChangeBy(JwtMutator administrator, String body) {
    return client.mutateWith(administrator).post().uri(USER_STORAGE_LIMIT_CHANGES)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange();
  }

  private static String userChange(String subject, String limitBytes) {
    return "{\"subject\": \"%s\", \"limitBytes\": %s}".formatted(subject, limitBytes);
  }

  private WebTestClient.ResponseSpec upload(String name) {
    return client.mutateWith(alice()).post().uri(filesPath(projects) + "?name=" + name)
        .contentType(MediaType.TEXT_PLAIN)
        .bodyValue("a")
        .exchange();
  }

  private void expectDeletedForGood(long fileId) {
    client.mutateWith(alice()).delete().uri(itemPath(fileId)).exchange().expectStatus().isNoContent();
    client.mutateWith(alice()).delete().uri(trashedItemPath(fileId)).exchange().expectStatus().isNoContent();
  }

  private static StorageUsage unusedOf(long limitBytes) {
    return new StorageUsage(limitBytes, 0L, limitBytes, 0L, StorageState.NORMAL);
  }
}

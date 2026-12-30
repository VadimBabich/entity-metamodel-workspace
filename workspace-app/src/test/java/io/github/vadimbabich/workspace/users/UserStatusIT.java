package io.github.vadimbabich.workspace.users;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STATUS_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.userStatusChange;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeAdministrator;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.UserState;
import io.github.vadimbabich.workspace.contract.model.UserStatusChange;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("A user's status")
class UserStatusIT {

  private static final String FEDERATED_SUBJECT = "f:5d3c0c1e-ldap:w.burke@example.org";
  private static final String ANY_ITEM_READ = "/api/v1/top-level-folders";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @BeforeEach
  void seedTwoCompanies() {
    fixtures.seedAcme();
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy(GLOBEX);
  }

  @Test
  @DisplayName("a user marked inactive is refused with a token that is still valid, and served once active again")
  void aUserMarkedInactiveIsRefusedUntilActiveAgain() {
    assertThat(statusOfARequestBy(alice())).isEqualTo(HttpStatus.OK);

    assertThat(statusSet(ALICE, UserState.INACTIVE)).isEqualTo(UserState.INACTIVE);

    client.mutateWith(alice()).get().uri(ANY_ITEM_READ).exchange()
        .expectStatus().isUnauthorized()
        .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");

    assertThat(statusSet(ALICE, UserState.ACTIVE)).isEqualTo(UserState.ACTIVE);

    assertThat(statusOfARequestBy(alice())).isEqualTo(HttpStatus.OK);
  }

  @Test
  @DisplayName("the mark holds in the company that set it: the user is served in another and still refused in the first")
  void theMarkHoldsInTheCompanyThatSetItAlone() {
    assertThat(statusOfARequestBy(alice())).isEqualTo(HttpStatus.OK);
    statusSet(ALICE, UserState.INACTIVE);

    assertThat(statusOfARequestBy(memberOf(GLOBEX, ALICE))).isEqualTo(HttpStatus.OK);

    assertThat(statusOfARequestBy(alice())).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  @DisplayName("a user who never used the service is marked, and refused at their first request without a row")
  void aUserWhoNeverUsedTheServiceIsMarked() {
    assertThat(statusSet(HEIDI, UserState.INACTIVE)).isEqualTo(UserState.INACTIVE);

    assertThat(statusOfARequestBy(heidi())).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(fixtures.rowsOf("app_user where sub = '%s'".formatted(HEIDI))).isZero();
  }

  @Test
  @DisplayName("an administrator's mark reaches no other company, whose own administrator sets its own")
  void anAdministratorsMarkReachesNoOtherCompany() {
    JwtMutator aliceOfGlobex = memberOf(GLOBEX, ALICE);
    JwtMutator globexAdministrator = holdingOnly(memberOf(GLOBEX, ADMINISTRATOR), ADMINISTRATOR_ROLE);
    statusSet(ALICE, UserState.INACTIVE);

    assertThat(statusOfARequestBy(aliceOfGlobex)).isEqualTo(HttpStatus.OK);

    statusChangeBy(globexAdministrator, userStatusChange(ALICE, "ACTIVE")).expectStatus().isOk();

    assertThat(marksOfAliceIn(ACME)).isOne();
    assertThat(marksOfAliceIn(GLOBEX)).isZero();
  }

  @Test
  void theMarkRecordsTheAdministratorWhoSetIt() {
    statusSet(ALICE, UserState.INACTIVE);

    assertThat(fixtures.rowsOf("inactive_user where sub = '%s' and marked_by = '%s'".formatted(ALICE, ADMINISTRATOR)))
        .isOne();
  }

  @Test
  @DisplayName("each change of the status is recorded once, under the administrator; sending it again leaves no record")
  void eachChangeOfTheStatusIsRecordedOnce() {
    fixtures.forgetRecordedChanges();

    for (UserState status : List.of(
        UserState.ACTIVE, UserState.INACTIVE, UserState.INACTIVE, UserState.ACTIVE, UserState.ACTIVE)) {
      statusSet(HEIDI, status);
    }

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsOnly("user");
          assertThat(recordedChanges).extracting(RecordedChange::affectedSubject).containsOnly(HEIDI);
          assertThat(recordedChanges).extracting(RecordedChange::actor).containsOnly(ADMINISTRATOR);
          assertThat(recordedChanges).extracting(RecordedChange::requestId).doesNotContainNull();
          assertThat(recordedChanges).extracting(RecordedChange::changes).containsExactly(
              json("{\"inactive\": {\"old\": false, \"new\": true}}"),
              json("{\"inactive\": {\"old\": true, \"new\": false}}"));
        })
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ACTIVE", "INACTIVE"})
  void sendingTheStatusAUserAlreadyHasChangesNothing(String status) {
    UserState stateTheUserHas = UserState.fromValue(status);
    statusSet(ALICE, stateTheUserHas);
    long marksAsFirstSet = marksOfAliceIn(ACME);

    assertThat(statusSet(ALICE, stateTheUserHas)).isEqualTo(stateTheUserHas);

    assertThat(marksOfAliceIn(ACME)).isEqualTo(marksAsFirstSet);
  }

  @Test
  @DisplayName("two administrators marking one user at once are both answered, and one mark is kept")
  void twoMarksOfOneUserAtOnceLeaveOne() {
    String markOfTheOther = FixtureDatabase.markingInactive(ALICE, "another");

    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherCommitted(
        markOfTheOther, () -> statusOf(statusChangeBy(acmeAdministrator(), userStatusChange(ALICE, "INACTIVE"))));

    expectAnswer(answer, HttpStatus.OK);
    assertThat(marksOfAliceIn(ACME)).isOne();
  }

  @Test
  @DisplayName("a subject of characters no path would carry is marked like any other")
  void aSubjectNoPathWouldCarryIsMarked() {
    assertThat(statusSet(FEDERATED_SUBJECT, UserState.INACTIVE)).isEqualTo(UserState.INACTIVE);

    assertThat(statusOfARequestBy(memberOf(ACME, FEDERATED_SUBJECT))).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "",
      "{}",
      "[]",
      "{\"subject\": \"sub-alice\"}",
      "{\"status\": \"INACTIVE\"}",
      "{\"subject\": null, \"status\": \"INACTIVE\"}",
      "{\"subject\": \"\", \"status\": \"INACTIVE\"}",
      "{\"subject\": \"sub\\u0000alice\", \"status\": \"INACTIVE\"}",
      "{\"subject\": \"sub-alice\", \"status\": null}",
      "{\"subject\": \"sub-alice\", \"status\": \"GONE\"}",
      "{\"subject\": \"sub-alice\", \"status\": \"inactive\"}",
      "{\"subject\": \"sub-alice\", \"status\": \"INACTIVE\", \"reason\": \"left\"}",
      "{\"subject\": \"sub-alice\", \"status\": \"INACTIVE\""})
  void aBodyOffTheSchemaIsRefusedAndMarksNobody(String body) {
    expectProblem(statusChangeBy(acmeAdministrator(), body), HttpStatus.BAD_REQUEST, INVALID_REQUEST);

    assertThat(fixtures.rowsOf("inactive_user")).isZero();
  }

  @Test
  void aBodyThatIsNotJsonByItsMediaTypeIsRefused() {
    client.mutateWith(acmeAdministrator()).post().uri(USER_STATUS_CHANGES)
        .contentType(MediaType.TEXT_PLAIN)
        .bodyValue("INACTIVE")
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
  }

  private UserState statusSet(String subject, UserState status) {
    UserStatusChange answered = statusChangeBy(acmeAdministrator(), userStatusChange(subject, status.getValue()))
        .expectStatus().isOk()
        .expectBody(UserStatusChange.class)
        .returnResult().getResponseBody();

    assertThat(answered).isNotNull();
    assertThat(answered.getSubject()).isEqualTo(subject);

    return answered.getStatus();
  }

  private WebTestClient.ResponseSpec statusChangeBy(JwtMutator caller, String body) {
    return client.mutateWith(caller).post().uri(USER_STATUS_CHANGES)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange();
  }

  private HttpStatus statusOfARequestBy(JwtMutator caller) {
    return statusOf(client.mutateWith(caller).get().uri(ANY_ITEM_READ).exchange());
  }

  private long marksOfAliceIn(String companyAlias) {
    return fixtures.rowsOf("""
        inactive_user join company using (company_id) where sub = '%s' and alias = '%s'
        """.formatted(ALICE, companyAlias));
  }
}

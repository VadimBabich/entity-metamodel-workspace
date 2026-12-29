package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.API_ROLES;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.organizationClaimFor;
import static io.github.vadimbabich.workspace.support.TestTokens.AUDIENCE;
import static io.github.vadimbabich.workspace.support.TestTokens.ISSUER;
import static io.github.vadimbabich.workspace.support.TestTokens.newRsaKeyPair;
import static io.github.vadimbabich.workspace.support.TestTokens.rolesClaims;
import static io.github.vadimbabich.workspace.support.TestTokens.signedToken;
import static io.github.vadimbabich.workspace.support.TestTokens.trustedSigningKey;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.TestTokens;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
class SignedTokenIT {

  private static final String SUBJECT = "6f1c2b4e-0000-4000-8000-00000000a11c";
  private static final String HEALTH = "/actuator/health/readiness";
  private static final String SERVER_ERROR_LOGGERS = "io.github.vadimbabich.workspace.web.error";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @BeforeEach
  void seedTheTokensCompany() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme')");
  }

  @Test
  void aTokenSignedByTheTrustedKeyIsAccepted() {
    String token = signedToken(SUBJECT, inAMinute());

    callWith(token).expectStatus().isOk();
  }

  @Test
  void aTokenCarryingOnlyTheRoleTheListingRequiresIsServed() {
    String token = TestTokens.signedTokenWithRoles(List.of("list"), List.of(), SUBJECT);

    callWith(token).expectStatus().isOk();
  }

  @Test
  void aTokenCarryingOnlyARealmRoleIsForbidden() {
    String token = TestTokens.signedTokenWithRoles(List.of(), List.of("realm-manager"), SUBJECT);

    callWith(token)
        .expectStatus().isForbidden()
        .expectBody()
        .jsonPath("$.type").isEqualTo(ProblemTypes.PERMISSION_DENIED);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("claimsWithoutExactlyOneCompany")
  @DisplayName("a token without exactly one company is unauthenticated whatever roles it holds, and writes no user row")
  void aTokenWithoutExactlyOneCompanyIsRefusedWhateverRolesItHolds(String shape, Map<String, Object> claims) {
    String token = TestTokens.signedTokenWithClaims(claims, SUBJECT);

    callWith(token)
        .expectStatus().isUnauthorized()
        .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");

    assertThat(fixtures.rowsOf("app_user")).as("user rows after a token with %s", shape).isZero();
  }

  private static List<Arguments> claimsWithoutExactlyOneCompany() {
    Map<String, Object> everyApiRole = rolesClaims(API_ROLES, List.of());
    Map<String, Object> twoCompanies = Map.of(ACME, everyApiRole, GLOBEX, everyApiRole);

    return List.of(
        Arguments.of("no organization claim", everyApiRole),
        Arguments.of("an empty organization claim", organizationAndTopLevelRoles(Map.of(), everyApiRole)),
        Arguments.of("two companies", Map.of("organization", twoCompanies)),
        Arguments.of("a list of one alias", organizationAndTopLevelRoles(List.of(ACME), everyApiRole)));
  }

  @Test
  void aTokenOfAnUnknownCompanyIsRefusedThoughItHoldsTheRole() {
    Map<String, Object> unknownCompany = Map.of("initech", rolesClaims(List.of("list"), List.of()));
    String token = TestTokens.signedTokenWithClaims(Map.of("organization", unknownCompany), SUBJECT);

    callWith(token).expectStatus().isUnauthorized();
  }

  // The tests start no management port, so an open health path answers 404.
  @Test
  @DisplayName("a token without a company is refused on the health path too, which is open to a request without a token")
  void aTokenWithoutACompanyIsRefusedOnTheHealthPath() {
    String token = TestTokens.signedTokenWithClaims(Map.of(), SUBJECT);

    client.get().uri(HEALTH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange()
        .expectStatus().isUnauthorized();
    client.get().uri(HEALTH).exchange()
        .expectStatus().isNotFound();
  }

  @Test
  @DisplayName("roles outside the company's entry open nothing: a listing in a company that gives no role is 403")
  void rolesOutsideTheCompanysEntryDoNotOpenItsListing() {
    fixtures.insertGlobex();
    String token = tokenForGlobexWithTopLevelRoles(List.of("list", "read", "write"), List.of());

    callWith(token)
        .expectStatus().isForbidden()
        .expectBody()
        .jsonPath("$.type").isEqualTo(ProblemTypes.PERMISSION_DENIED);
  }

  @Test
  @DisplayName("the administrator's role outside the company's entry marks nobody there")
  void anAdministratorsRoleOutsideTheCompanysEntryMarksNobodyThere() {
    fixtures.insertGlobex();
    String token = tokenForGlobexWithTopLevelRoles(List.of(), List.of(ADMINISTRATOR_ROLE));

    client.post().uri(ListingRequests.USER_STATUS_CHANGES)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(ListingRequests.userStatusChange(ALICE, "INACTIVE"))
        .exchange()
        .expectStatus().isForbidden();

    assertThat(fixtures.rowsOf("inactive_user")).isZero();
  }

  private static String tokenForGlobexWithTopLevelRoles(List<String> apiRoles, List<String> realmRoles) {
    Map<String, Object> claims =
        organizationAndTopLevelRoles(organizationClaimFor(GLOBEX), rolesClaims(apiRoles, realmRoles));

    return TestTokens.signedTokenWithClaims(claims, SUBJECT);
  }

  private static Map<String, Object> organizationAndTopLevelRoles(
      Object organizationClaim, Map<String, Object> topLevelRoles) {
    Map<String, Object> claims = new HashMap<>(topLevelRoles);
    claims.put("organization", organizationClaim);

    return Map.copyOf(claims);
  }

  @Test
  void aTokenIssuedToAnotherClientOfTheRealmIsRefused() {
    String token = TestTokens.signedTokenIssuedTo("other-app", SUBJECT);

    callWith(token).expectStatus().isUnauthorized();
  }

  @Test
  void theSameTokenIssuedToANamedClientIsServed() {
    String token = TestTokens.signedTokenIssuedTo("workspace-dev-cli", SUBJECT);

    callWith(token).expectStatus().isOk();
  }

  @Test
  void aTokenSignedByAnotherKeyIsRefused() {
    PrivateKey untrustedKey = newRsaKeyPair().getPrivate();
    String token = signedToken(untrustedKey, ISSUER, AUDIENCE, SUBJECT, inAMinute());

    callWith(token).expectStatus().isUnauthorized();
  }

  @Test
  void aTokenForAnotherAudienceIsRefused() {
    String token = signedToken(trustedSigningKey(), ISSUER, "account", SUBJECT, inAMinute());

    callWith(token).expectStatus().isUnauthorized();
  }

  @Test
  void aTokenFromAnotherIssuerIsRefused() {
    String otherIssuer = "http://localhost:8180/realms/other";
    String token = signedToken(trustedSigningKey(), otherIssuer, AUDIENCE, SUBJECT, inAMinute());

    callWith(token).expectStatus().isUnauthorized();
  }

  // Past Spring's default clock skew of 60 seconds.
  @Test
  void aTokenExpiredMoreThanTheClockSkewAgoIsRefused() {
    String token = signedToken(SUBJECT, Instant.now().minusSeconds(120));

    callWith(token).expectStatus().isUnauthorized();
  }

  private static Instant inAMinute() {
    return Instant.now().plusSeconds(60);
  }

  private WebTestClient.ResponseSpec callWith(String token) {
    return client.get()
        .uri(ListingRequests.TOP_LEVEL)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .exchange();
  }

  @Test
  void aTokenWhoseSigningKeysCannotBeObtainedIsAnsweredLaterNotRefused() {
    String token = TestTokens.signedTokenNamingAnUnavailableKey(SUBJECT);

    callWith(token)
        .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "10")
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(ProblemTypes.BASE + "identity-provider-unavailable")
        .jsonPath("$.title").isEqualTo("Identity provider unavailable");
  }

  @Test
  void anUnavailableIdentityProvidersErrorLineCarriesItsCodeAndNoStackTrace() {
    String token = TestTokens.signedTokenNamingAnUnavailableKey(SUBJECT);

    try (LogCapture serverErrorLog = LogCapture.open(SERVER_ERROR_LOGGERS, Level.ERROR)) {
      callWith(token).expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

      List<ILoggingEvent> serverErrorLines = serverErrorLog.events();

      assertThat(serverErrorLines).hasSize(1);
      assertThat(LogCapture.keyValueOf(serverErrorLines.getFirst(), "error.code"))
          .isEqualTo("identity-provider-unavailable");
      assertThat(serverErrorLines.getFirst().getKeyValuePairs())
          .extracting(keyValuePair -> keyValuePair.key)
          .doesNotContain("error.stack_trace");
    }
  }
}

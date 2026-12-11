package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.TestTokens.AUDIENCE;
import static io.github.vadimbabich.workspace.support.TestTokens.ISSUER;
import static io.github.vadimbabich.workspace.support.TestTokens.newRsaKeyPair;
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
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
class SignedTokenIT {

  private static final String SUBJECT = "6f1c2b4e-0000-4000-8000-00000000a11c";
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

  // Beyond Spring's default clock skew of 60 seconds, so the expiry is not forgiven.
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

package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.LogCapture.keyValueOf;
import static io.github.vadimbabich.workspace.support.LogCapture.keysOf;
import static io.github.vadimbabich.workspace.support.TestTokens.signedToken;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.support.TestTokens;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Security event lines: one for each refused token, refused authorization and invalid request")
class SecurityEventLinesIT {

  private static final String SECURITY_EVENT_LOGGER = "io.github.vadimbabich.workspace.web.error.SecurityEventLog";
  private static final String SUBJECT = "6f1c2b4e-0000-4000-8000-00000000e7e7";
  private static final String NOT_A_TOKEN = "not-a-jwt";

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
  @DisplayName("a request without a token writes one refused-token warning that names no user")
  void aRequestWithoutATokenWritesOneRefusedTokenLine() {
    ILoggingEvent line = onlyLineOf(() -> client.get().uri(ListingRequests.TOP_LEVEL).exchange(), HttpStatus.UNAUTHORIZED);

    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(keyValueOf(line, "event.action")).isEqualTo("authn_login_fail");
    assertThat(keyValueOf(line, "event.outcome")).isEqualTo("failure");
    assertThat(keyValueOf(line, "event.reason")).isEqualTo("no bearer token");
    assertThat(keysOf(line)).isNotEmpty().doesNotContain("user.id");
  }

  @Test
  @DisplayName("an expired token is refused as expired")
  void anExpiredTokenIsRefusedAsExpired() {
    String expiredToken = signedToken(SUBJECT, Instant.now().minusSeconds(600));

    ILoggingEvent line = onlyLineOf(() -> callWith(expiredToken), HttpStatus.UNAUTHORIZED);

    assertThat(keyValueOf(line, "event.reason")).isEqualTo("expired");
    assertThat(line.getKeyValuePairs().toString()).doesNotContain(expiredToken);
  }

  @Test
  @DisplayName("a token that is no JWT is refused as invalid, and the line does not repeat it")
  void aTokenThatIsNoJwtIsRefusedAsInvalid() {
    ILoggingEvent line = onlyLineOf(() -> callWith(NOT_A_TOKEN), HttpStatus.UNAUTHORIZED);

    assertThat(keyValueOf(line, "event.reason")).isEqualTo("invalid");
    assertThat(line.getKeyValuePairs().toString()).doesNotContain(NOT_A_TOKEN);
  }

  @Test
  @DisplayName("a malformed bearer header is refused as invalid, not with the framework's own text")
  void aMalformedBearerHeaderIsRefusedAsInvalid() {
    ILoggingEvent line = onlyLineOf(() -> callWith("not a token !"), HttpStatus.UNAUTHORIZED);

    assertThat(keyValueOf(line, "event.reason")).isEqualTo("invalid");
  }

  @Test
  @DisplayName("a token issued to another client is refused for its claims")
  void aTokenOfAnotherClientIsRefusedForItsClaims() {
    String otherClientsToken = TestTokens.signedTokenIssuedTo("other-app", SUBJECT);

    ILoggingEvent line = onlyLineOf(() -> callWith(otherClientsToken), HttpStatus.UNAUTHORIZED);

    assertThat(keyValueOf(line, "event.reason")).isEqualTo("claims");
  }

  @Test
  @DisplayName("a valid token the application refuses names its user and the application's reason")
  void aValidTokenTheApplicationRefusesNamesItsUser() {
    fixtures.deleteAllRows().block();
    String tokenOfAnUnknownCompany = signedToken(SUBJECT, inAMinute());

    ILoggingEvent line = onlyLineOf(() -> callWith(tokenOfAnUnknownCompany), HttpStatus.UNAUTHORIZED);

    assertThat(keyValueOf(line, "event.action")).isEqualTo("authn_login_fail");
    assertThat(keyValueOf(line, "event.reason")).isEqualTo("the token names an unknown organization");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
  }

  @Test
  @DisplayName("a valid token that names no company, refused before it has a principal, names its user too")
  void aValidTokenThatNamesNoCompanyNamesItsUser() {
    String tokenOfNoCompany = TestTokens.signedTokenWithClaims(Map.of(), SUBJECT);

    ILoggingEvent line = onlyLineOf(() -> callWith(tokenOfNoCompany), HttpStatus.UNAUTHORIZED);

    assertThat(keyValueOf(line, "event.action")).isEqualTo("authn_login_fail");
    assertThat(keyValueOf(line, "event.reason")).isEqualTo("the token names no organization");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
  }

  @Test
  @DisplayName("a token without the role an operation needs writes one refused-authorization warning")
  void aTokenWithoutTheRoleWritesOneRefusedAuthorizationLine() {
    String tokenWithoutApiRoles = TestTokens.signedTokenWithRoles(List.of(), List.of("realm-manager"), SUBJECT);

    ILoggingEvent line = onlyLineOf(() -> callWith(tokenWithoutApiRoles), HttpStatus.FORBIDDEN);

    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(keyValueOf(line, "event.action")).isEqualTo("authz_fail");
    assertThat(keyValueOf(line, "event.outcome")).isEqualTo("failure");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
    assertThat(keyValueOf(line, "url.path")).isEqualTo(ListingRequests.TOP_LEVEL);
  }

  @Test
  @DisplayName("an invalid request writes one information line with its problem's code and no parameter value")
  void anInvalidRequestWritesOneInformationLine() {
    String token = signedToken(SUBJECT, inAMinute());

    ILoggingEvent line = onlyLineOf(
        () -> callWith(ListingRequests.TOP_LEVEL + "?limit=-5", token), HttpStatus.BAD_REQUEST);

    assertThat(line.getLevel()).isEqualTo(Level.INFO);
    assertThat(keyValueOf(line, "event.action")).isEqualTo("input_validation_fail");
    assertThat(keyValueOf(line, "event.outcome")).isEqualTo("failure");
    assertThat(keyValueOf(line, "error.code")).isEqualTo("invalid-request");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
    assertThat(line.getKeyValuePairs().toString()).doesNotContain("-5");
  }

  private ILoggingEvent onlyLineOf(Supplier<WebTestClient.ResponseSpec> refusedCall, HttpStatus expectedStatus) {
    try (LogCapture eventLines = LogCapture.open(SECURITY_EVENT_LOGGER, Level.INFO)) {
      refusedCall.get().expectStatus().isEqualTo(expectedStatus);

      List<ILoggingEvent> lines = eventLines.events();

      assertThat(lines).as("security event lines of the %s", expectedStatus).hasSize(1);

      return lines.getFirst();
    }
  }

  private WebTestClient.ResponseSpec callWith(String token) {
    return callWith(ListingRequests.TOP_LEVEL, token);
  }

  private WebTestClient.ResponseSpec callWith(String uri, String token) {
    return client.get()
        .uri(uri)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .exchange();
  }

  private static Instant inAMinute() {
    return Instant.now().plusSeconds(60);
  }
}

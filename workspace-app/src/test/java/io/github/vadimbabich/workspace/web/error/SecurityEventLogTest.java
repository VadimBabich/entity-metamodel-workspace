package io.github.vadimbabich.workspace.web.error;

import static io.github.vadimbabich.workspace.support.LogCapture.keyValueOf;
import static io.github.vadimbabich.workspace.support.LogCapture.keysOf;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.support.LogCapture;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class SecurityEventLogTest {

  private static final int UNAUTHENTICATED_LINES_PER_MINUTE = 10;
  private static final String SUBJECT = "6f1c2b4e-0000-4000-8000-00000000a11c";
  private static final String FOLDER_PATH = "/api/v1/folders/7/children";

  private final AdjustableClock clock = new AdjustableClock(Instant.parse("2026-12-11T10:00:00Z"));
  private final SecurityEventLog securityEvents =
      new SecurityEventLog(new SecurityEventProperties(UNAUTHENTICATED_LINES_PER_MINUTE), clock);

  private LogCapture eventLines;

  @BeforeEach
  void captureTheEventLines() {
    eventLines = LogCapture.open(SecurityEventLog.class.getName(), Level.INFO);
  }

  @AfterEach
  void releaseTheEventLines() {
    eventLines.close();
  }

  @Test
  void aRefusedTokenOfNoKnownCallerIsAWarningThatNamesNoUser() {
    StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "expired")).verifyComplete();

    ILoggingEvent line = onlyLine();

    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(keyValueOf(line, "event.action")).isEqualTo("authn_login_fail");
    assertThat(keyValueOf(line, "event.outcome")).isEqualTo("failure");
    assertThat(keyValueOf(line, "event.reason")).isEqualTo("expired");
    assertThat(keysOf(line)).contains("http.request.id").doesNotContain("user.id");
  }

  @Test
  void aBurstOfRefusedTokensOfNoKnownCallerWritesOnlyTheMinutesShare() {
    for (int refusal = 0; refusal < 1_000; refusal++) {
      StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();
    }

    assertThat(eventLines.events()).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE);
  }

  @Test
  void theNextMinuteHasItsOwnShare() {
    for (int refusal = 0; refusal < UNAUTHENTICATED_LINES_PER_MINUTE; refusal++) {
      StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();
    }

    clock.advance(Duration.ofMinutes(1));
    StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();

    assertThat(eventLines.events()).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE + 1);
  }

  @Test
  void requestsWithoutATokenDoNotUseUpTheShareOfRefusedTokens() {
    for (int refusal = 0; refusal < 1_000; refusal++) {
      StepVerifier.create(securityEvents.refusedForNoToken(anonymousRequest())).verifyComplete();
    }

    StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();

    List<ILoggingEvent> lines = eventLines.events();

    assertThat(lines).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE + 1);
    assertThat(keyValueOf(lines.getLast(), "event.reason")).isEqualTo("invalid");
  }

  @Test
  void theFirstLineAfterAMinuteThatHeldLinesBackSaysHowMany() {
    for (int refusal = 0; refusal < 1_000; refusal++) {
      StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();
    }

    clock.advance(Duration.ofMinutes(1));
    StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();

    List<ILoggingEvent> linesOfTheNextMinute = eventLines.events().subList(
        UNAUTHENTICATED_LINES_PER_MINUTE, eventLines.events().size());

    assertThat(linesOfTheNextMinute).hasSize(2);
    assertThat(keyValueOf(linesOfTheNextMinute.getFirst(), "heldBackLines"))
        .isEqualTo(String.valueOf(1_000 - UNAUTHENTICATED_LINES_PER_MINUTE));
    assertThat(keyValueOf(linesOfTheNextMinute.getFirst(), "event.reason")).isEqualTo("refused token");
    assertThat(keyValueOf(linesOfTheNextMinute.getLast(), "event.reason")).isEqualTo("invalid");
  }

  @Test
  void theHeldBackLineOfRequestsWithoutATokenNamesItsShare() {
    for (int refusal = 0; refusal < 1_000; refusal++) {
      StepVerifier.create(securityEvents.refusedForNoToken(anonymousRequest())).verifyComplete();
    }

    clock.advance(Duration.ofMinutes(1));
    StepVerifier.create(securityEvents.refusedForNoToken(anonymousRequest())).verifyComplete();

    ILoggingEvent heldBackLine = eventLines.events().get(UNAUTHENTICATED_LINES_PER_MINUTE);

    assertThat(keyValueOf(heldBackLine, "event.reason")).isEqualTo("no bearer token");
  }

  @Test
  void aRefusalStampedWithAnEarlierMinuteDoesNotOpenTheCurrentMinuteAgain() {
    clock.advance(Duration.ofMinutes(1));
    for (int refusal = 0; refusal < UNAUTHENTICATED_LINES_PER_MINUTE; refusal++) {
      StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();
    }

    clock.advance(Duration.ofSeconds(-1));
    StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();
    clock.advance(Duration.ofSeconds(1));

    for (int refusal = 0; refusal < UNAUTHENTICATED_LINES_PER_MINUTE; refusal++) {
      StepVerifier.create(securityEvents.refusedToken(anonymousRequest(), "invalid")).verifyComplete();
    }

    assertThat(eventLines.events()).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE);
  }

  @Test
  void refusalsArrivingAtOnceStillWriteOnlyTheMinutesShare() {
    try (ExecutorService callers = Executors.newFixedThreadPool(8)) {
      for (int refusal = 0; refusal < 4_000; refusal++) {
        callers.execute(() -> securityEvents.refusedToken(anonymousRequest(), "invalid").block());
      }
    }

    assertThat(eventLines.events()).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE);
  }

  @Test
  void aRefusedTokenOfAKnownCallerNamesTheUserAndIsNeverHeldBack() {
    for (int refusal = 0; refusal < UNAUTHENTICATED_LINES_PER_MINUTE * 2; refusal++) {
      StepVerifier.create(securityEvents.refusedToken(requestOfAKnownCaller(), "the user is disabled")).verifyComplete();
    }

    List<ILoggingEvent> lines = eventLines.events();

    assertThat(lines).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE * 2);
    assertThat(keyValueOf(lines.getFirst(), "user.id")).isEqualTo(SUBJECT);
    assertThat(keyValueOf(lines.getFirst(), "event.reason")).isEqualTo("the user is disabled");
  }

  @Test
  void aRefusedValidTokenWithoutAPrincipalNamesItsSubject() {
    StepVerifier.create(securityEvents.refusedValidToken(anonymousRequest(), "the token names no organization", SUBJECT))
        .verifyComplete();

    ILoggingEvent line = onlyLine();

    assertThat(keyValueOf(line, "event.action")).isEqualTo("authn_login_fail");
    assertThat(keyValueOf(line, "event.reason")).isEqualTo("the token names no organization");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
  }

  @Test
  void refusedValidTokensWithoutAPrincipalAreNeverHeldBack() {
    for (int refusal = 0; refusal < UNAUTHENTICATED_LINES_PER_MINUTE * 2; refusal++) {
      StepVerifier.create(securityEvents.refusedValidToken(anonymousRequest(), "the token names no organization", SUBJECT))
          .verifyComplete();
    }

    assertThat(eventLines.events()).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE * 2);
  }

  @Test
  void aRefusedValidTokenWithoutASubjectNamesNoUserAndKeepsToTheMinutesShare() {
    for (int refusal = 0; refusal < UNAUTHENTICATED_LINES_PER_MINUTE * 2; refusal++) {
      StepVerifier.create(securityEvents.refusedValidToken(anonymousRequest(), "the token names no subject", null))
          .verifyComplete();
    }

    List<ILoggingEvent> lines = eventLines.events();

    assertThat(lines).hasSize(UNAUTHENTICATED_LINES_PER_MINUTE);
    assertThat(keysOf(lines.getFirst())).doesNotContain("user.id");
  }

  @Test
  void aRefusedAuthorizationIsAWarningThatNamesTheUserAndThePath() {
    StepVerifier.create(securityEvents.refusedAuthorization(requestOfAKnownCaller())).verifyComplete();

    ILoggingEvent line = onlyLine();

    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(keyValueOf(line, "event.action")).isEqualTo("authz_fail");
    assertThat(keyValueOf(line, "event.outcome")).isEqualTo("failure");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
    assertThat(keyValueOf(line, "url.path")).isEqualTo(FOLDER_PATH);
  }

  @Test
  void aPermissionDeniedIsOneRefusedAuthorization() {
    StepVerifier.create(answeredWith(ProblemCondition.PERMISSION_DENIED)).verifyComplete();

    assertThat(keyValueOf(onlyLine(), "event.action")).isEqualTo("authz_fail");
  }

  @Test
  void aWriteOverAStorageLimitIsNoSecurityEvent() {
    StepVerifier.create(answeredWith(ProblemCondition.QUOTA_EXCEEDED)).verifyComplete();

    assertThat(eventLines.events()).isEmpty();
  }

  @Test
  void anInvalidRequestIsAnInformationLineWithItsProblemsCode() {
    StepVerifier.create(securityEvents.refusedInvalidRequest(requestOfAKnownCaller(), "invalid-cursor")).verifyComplete();

    ILoggingEvent line = onlyLine();

    assertThat(line.getLevel()).isEqualTo(Level.INFO);
    assertThat(keyValueOf(line, "event.action")).isEqualTo("input_validation_fail");
    assertThat(keyValueOf(line, "event.outcome")).isEqualTo("failure");
    assertThat(keyValueOf(line, "error.code")).isEqualTo("invalid-cursor");
    assertThat(keyValueOf(line, "user.id")).isEqualTo(SUBJECT);
  }

  @Test
  void aRefusedAuthorizationsPathIsCutAtAThousandCharacters() {
    String longPath = "/api/v1/folders/" + "7".repeat(3_000);
    ServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(longPath)).mutate()
        .principal(Mono.just(() -> SUBJECT))
        .build();

    StepVerifier.create(securityEvents.refusedAuthorization(exchange)).verifyComplete();

    assertThat(keyValueOf(onlyLine(), "url.path")).hasSize(1_000).startsWith("/api/v1/folders/7");
  }

  @Test
  void noLineCarriesTheQueryString() {
    MockServerHttpRequest request = MockServerHttpRequest.get(FOLDER_PATH + "?q=private-search-text").build();
    ServerWebExchange exchange = MockServerWebExchange.from(request).mutate()
        .principal(Mono.just(() -> SUBJECT))
        .build();

    StepVerifier.create(securityEvents.refusedAuthorization(exchange)).verifyComplete();

    assertThat(onlyLine().getKeyValuePairs().toString()).doesNotContain("private-search-text");
  }

  private Mono<Void> answeredWith(ProblemCondition condition) {
    ProblemDetail answeredProblem = new ProblemConditionException(condition).getBody();

    return securityEvents.refusedWith(requestOfAKnownCaller(), answeredProblem);
  }

  private ILoggingEvent onlyLine() {
    List<ILoggingEvent> lines = eventLines.events();

    assertThat(lines).hasSize(1);

    return lines.getFirst();
  }

  private static ServerWebExchange anonymousRequest() {
    return MockServerWebExchange.from(MockServerHttpRequest.get(FOLDER_PATH));
  }

  private static ServerWebExchange requestOfAKnownCaller() {
    return anonymousRequest().mutate().principal(Mono.just(() -> SUBJECT)).build();
  }

  private static final class AdjustableClock extends Clock {

    private Instant now;

    private AdjustableClock(Instant start) {
      this.now = start;
    }

    private void advance(Duration elapsed) {
      now = now.plus(elapsed);
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
  }
}

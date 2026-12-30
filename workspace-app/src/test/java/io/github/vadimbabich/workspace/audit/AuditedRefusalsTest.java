package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("Recording a refused request")
class AuditedRefusalsTest {

  private static final Duration JUST_UNDER_TWO_SECONDS = Duration.ofMillis(1_999);

  private final RefusalService refusals = mock(RefusalService.class);
  private final AuditedRefusals auditedRefusals = new AuditedRefusals(refusals, Tracer.NOOP);

  @Test
  @DisplayName("is given up after two seconds without an answer, with one ERROR line")
  void isGivenUpAfterTwoSeconds() {
    when(refusals.record(any())).thenReturn(Mono.never());

    try (LogCapture log = LogCapture.open(AuditedRefusals.class.getName(), Level.ERROR)) {
      StepVerifier.withVirtualTime(() -> auditedRefusals.recordRefusal(requestOfAlice(), permissionDenied()))
          .expectSubscription()
          .expectNoEvent(JUST_UNDER_TWO_SECONDS)
          .thenAwait(Duration.ofMillis(1))
          .expectComplete()
          .verify(Duration.ofSeconds(5));

      assertThat(log.events()).singleElement().satisfies(line -> {
        assertThat(LogCapture.keysOf(line)).containsExactly("http.request.id", "error.type", "error.message");
        assertThat(LogCapture.keyValueOf(line, "error.type")).isEqualTo(TimeoutException.class.getName());
      });
    }
  }

  private static ServerWebExchange requestOfAlice() {
    Jwt token = Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject(ALICE)
        .claim("organization", Map.of(ACME, Map.of()))
        .build();

    return MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/top-level-folders"))
        .mutate()
        .principal(Mono.just(new JwtAuthenticationToken(token)))
        .build();
  }

  private static ProblemDetail permissionDenied() {
    ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.FORBIDDEN);

    problem.setType(ProblemCondition.typeOfCode(ProblemCondition.PERMISSION_DENIED.code()));

    return problem;
  }
}

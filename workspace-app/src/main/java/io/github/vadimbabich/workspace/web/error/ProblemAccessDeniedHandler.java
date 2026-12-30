package io.github.vadimbabich.workspace.web.error;

import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
class ProblemAccessDeniedHandler implements ServerAccessDeniedHandler {

  private final ProblemDetails problems;
  private final ProblemResponseWriter problemWriter;
  private final SecurityEventLog securityEvents;
  private final RefusalRecorder refusals;

  ProblemAccessDeniedHandler(
      ProblemDetails problems, ProblemResponseWriter problemWriter, SecurityEventLog securityEvents,
      RefusalRecorder refusals) {
    this.problems = problems;
    this.problemWriter = problemWriter;
    this.securityEvents = securityEvents;
    this.refusals = refusals;
  }

  @Override
  public Mono<Void> handle(ServerWebExchange exchange, AccessDeniedException refusal) {
    ProblemDetail problem = problems.of(ProblemCondition.PERMISSION_DENIED, exchange);

    return securityEvents.refusedAuthorization(exchange)
        .then(refusals.recordRefusal(exchange, problem))
        .then(problemWriter.write(problem, exchange));
  }
}

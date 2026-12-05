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

  ProblemAccessDeniedHandler(ProblemDetails problems, ProblemResponseWriter problemWriter) {
    this.problems = problems;
    this.problemWriter = problemWriter;
  }

  @Override
  public Mono<Void> handle(ServerWebExchange exchange, AccessDeniedException refusal) {
    ProblemDetail problem = problems.of(ProblemCondition.PERMISSION_DENIED, exchange);

    return problemWriter.write(problem, exchange);
  }
}

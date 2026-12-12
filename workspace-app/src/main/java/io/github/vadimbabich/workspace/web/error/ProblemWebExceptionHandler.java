package io.github.vadimbabich.workspace.web.error;

import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

@Component
@Order(ProblemWebExceptionHandler.BEFORE_BOOTS_ERROR_HANDLER)
class ProblemWebExceptionHandler implements WebExceptionHandler {

  static final int BEFORE_BOOTS_ERROR_HANDLER = -2;

  private final ProblemDetails problems;
  private final ProblemResponseWriter problemWriter;
  private final ServerErrorLog serverErrorLog;
  private final SecurityEventLog securityEvents;

  ProblemWebExceptionHandler(
      ProblemDetails problems,
      ProblemResponseWriter problemWriter,
      ServerErrorLog serverErrorLog,
      SecurityEventLog securityEvents) {
    this.problems = problems;
    this.problemWriter = problemWriter;
    this.serverErrorLog = serverErrorLog;
    this.securityEvents = securityEvents;
  }

  @Override
  public Mono<Void> handle(ServerWebExchange exchange, Throwable failure) {
    if (exchange.getResponse().isCommitted()) {
      return Mono.error(failure);
    }

    if (failure instanceof ErrorResponse errorResponse) {
      return writeErrorResponse(exchange, failure, errorResponse);
    }

    return writeUnexpectedFailure(exchange, failure);
  }

  private Mono<Void> writeErrorResponse(ServerWebExchange exchange, Throwable failure, ErrorResponse errorResponse) {
    ProblemDetail problem = problems.completed(errorResponse.getBody(), exchange);
    HttpStatusCode status = errorResponse.getStatusCode();

    if (status.is5xxServerError()) {
      serverErrorLog.write(exchange, status, failure);
    }

    exchange.getResponse().getHeaders().addAll(errorResponse.getHeaders());

    return securityEvents.refusedWith(exchange, problem)
        .then(problemWriter.write(problem, exchange));
  }

  private Mono<Void> writeUnexpectedFailure(ServerWebExchange exchange, Throwable failure) {
    serverErrorLog.write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, failure);

    ProblemDetail internalError = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    ProblemDetail problem = problems.completed(internalError, exchange);

    return problemWriter.write(problem, exchange);
  }
}

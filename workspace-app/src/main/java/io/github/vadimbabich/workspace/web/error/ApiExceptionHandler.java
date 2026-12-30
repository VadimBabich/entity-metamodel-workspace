package io.github.vadimbabich.workspace.web.error;

import io.github.vadimbabich.workspace.config.StorageQuotaExceededException;
import java.util.List;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.reactive.result.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private final ProblemDetails problems;
  private final ServerErrorLog serverErrorLog;
  private final SecurityEventLog securityEvents;
  private final RefusalRecorder refusals;

  ApiExceptionHandler(
      ProblemDetails problems, ServerErrorLog serverErrorLog, SecurityEventLog securityEvents,
      RefusalRecorder refusals) {
    this.problems = problems;
    this.serverErrorLog = serverErrorLog;
    this.securityEvents = securityEvents;
    this.refusals = refusals;
  }

  @ExceptionHandler
  Mono<ResponseEntity<Object>> handleStorageQuotaExceeded(
      StorageQuotaExceededException exceededQuota, ServerWebExchange exchange) {
    ProblemConditionException refusal = new ProblemConditionException(ProblemCondition.QUOTA_EXCEEDED, exceededQuota);
    ProblemDetail problem = refusal.getBody();
    OptionalLong requestedBytes = exceededQuota.requestedBytes();

    problem.setProperty("scope", exceededQuota.scope());
    problem.setProperty("limitBytes", exceededQuota.limitBytes());
    problem.setProperty("usedBytes", exceededQuota.usedBytes());

    if (requestedBytes.isPresent()) {
      problem.setProperty("requestedBytes", requestedBytes.getAsLong());
    }

    return answeredWith(refusal, refusal.getHeaders(), exchange);
  }

  // A converter's refusal, such as an unknown sort key, arrives wrapped as a binding failure; answered with its own
  // problem rather than the generic invalid-request it would otherwise become.
  @Override
  protected Mono<ResponseEntity<Object>> handleServerWebInputException(
      ServerWebInputException exception,
      HttpHeaders headers,
      HttpStatusCode status,
      ServerWebExchange exchange) {

    Throwable cause = exception.getCause();

    while (cause != null) {
      if (cause instanceof ProblemConditionException refusal) {
        return answeredWith(refusal, headers, exchange);
      }

      if (cause instanceof UnrecognizedPropertyException unknownMember) {
        List<InvalidInput> invalidParts = List.of(InvalidInput.unknownMember(unknownMember));

        exception.getBody().setProperty(ProblemConditionException.ERRORS, invalidParts);
      }

      cause = cause.getCause();
    }

    return super.handleServerWebInputException(exception, headers, status, exchange);
  }

  @Override
  protected Mono<ResponseEntity<Object>> handleExceptionInternal(
      Exception exception,
      @Nullable Object body,
      @Nullable HttpHeaders headers,
      HttpStatusCode status,
      ServerWebExchange exchange) {

    if (status.is5xxServerError()) {
      serverErrorLog.write(exchange, status, exception);
    }

    // The answer is made first and held back, so a client that leaves meanwhile cancels the record and not the security
    // event.
    return super.handleExceptionInternal(exception, body, headers, status, exchange)
        .delayUntil(_ -> recorded(exception, exchange));
  }

  // The refused transaction has ended by now, so the record is not rolled back with it.
  private Mono<Void> recorded(Exception exception, ServerWebExchange exchange) {
    if (exception instanceof MissingReferencedItemException missingReference) {
      return refusals.recordRefusedReference(
          exchange, missingReference.getBody(), missingReference.referencedItemId());
    }

    if (exception instanceof ErrorResponse refusal) {
      return refusals.recordRefusal(exchange, refusal.getBody());
    }

    return Mono.empty();
  }

  @Override
  protected Mono<ResponseEntity<Object>> createResponseEntity(
      @Nullable Object body,
      @Nullable HttpHeaders headers,
      HttpStatusCode status,
      ServerWebExchange exchange) {

    if (body instanceof ProblemDetail problem) {
      ProblemDetail completedProblem = problems.completed(problem, exchange);

      return securityEvents.refusedWith(exchange, completedProblem)
          .then(super.createResponseEntity(completedProblem, headers, status, exchange));
    }

    return super.createResponseEntity(body, headers, status, exchange);
  }

  private Mono<ResponseEntity<Object>> answeredWith(
      ProblemConditionException refusal, HttpHeaders headers, ServerWebExchange exchange) {
    return handleExceptionInternal(refusal, refusal.getBody(), headers, refusal.getStatusCode(), exchange);
  }
}

package io.github.vadimbabich.workspace.web.error;

import java.security.Principal;
import java.time.Clock;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

// Anyone can cause these refusals, so their lines are capped per minute; the metric still counts each one. Requests
// without a token have their own share, or they would crowd out the refused tokens.
@Component
class SecurityEventLog {

  private static final Logger LOG = LoggerFactory.getLogger(SecurityEventLog.class);
  private static final String NO_KNOWN_CALLER = "";
  private static final String FAILURE = "failure";

  private static final String AUTHN_LOGIN_FAIL = "authn_login_fail";
  private static final String AUTHZ_FAIL = "authz_fail";
  private static final String INPUT_VALIDATION_FAIL = "input_validation_fail";

  private static final String NO_BEARER_TOKEN = "no bearer token";
  private static final String REFUSED_TOKEN = "refused token";

  private final Share linesWithoutAToken;
  private final Share linesOfRefusedTokens;

  SecurityEventLog(SecurityEventProperties properties, Clock clock) {
    int linesPerMinute = properties.unauthenticatedLinesPerMinute();

    this.linesWithoutAToken = new Share(NO_BEARER_TOKEN, new LinesPerMinute(linesPerMinute, clock));
    this.linesOfRefusedTokens = new Share(REFUSED_TOKEN, new LinesPerMinute(linesPerMinute, clock));
  }

  Mono<Void> refusedToken(ServerWebExchange exchange, String reason) {
    return subjectOf(exchange)
        .doOnNext(subject -> writeRefusedToken(exchange, subject, reason, linesOfRefusedTokens))
        .then();
  }

  Mono<Void> refusedValidToken(ServerWebExchange exchange, String reason, @Nullable String tokenSubject) {
    String subjectWithoutAPrincipal = Objects.requireNonNullElse(tokenSubject, NO_KNOWN_CALLER);

    return subjectOf(exchange, subjectWithoutAPrincipal)
        .doOnNext(subject -> writeRefusedToken(exchange, subject, reason, linesOfRefusedTokens))
        .then();
  }

  Mono<Void> refusedForNoToken(ServerWebExchange exchange) {
    return subjectOf(exchange)
        .doOnNext(subject -> writeRefusedToken(exchange, subject, NO_BEARER_TOKEN, linesWithoutAToken))
        .then();
  }

  Mono<Void> refusedWith(ServerWebExchange exchange, ProblemDetail answeredProblem) {
    int answeredStatus = answeredProblem.getStatus();

    // The caller had the right to write.
    if (ProblemCondition.QUOTA_EXCEEDED.type().equals(answeredProblem.getType())) {
      return Mono.empty();
    }

    if (answeredStatus == HttpStatus.FORBIDDEN.value()) {
      return refusedAuthorization(exchange);
    }

    if (answeredStatus == HttpStatus.BAD_REQUEST.value()) {
      return refusedInvalidRequest(exchange, ProblemCodes.codeOf(answeredProblem));
    }

    return Mono.empty();
  }

  Mono<Void> refusedAuthorization(ServerWebExchange exchange) {
    return subjectOf(exchange)
        .doOnNext(subject -> writeRefusedAuthorization(exchange, subject))
        .then();
  }

  Mono<Void> refusedInvalidRequest(ServerWebExchange exchange, String errorCode) {
    return subjectOf(exchange)
        .doOnNext(subject -> writeRefusedInvalidRequest(exchange, subject, errorCode))
        .then();
  }

  private void writeRefusedToken(
      ServerWebExchange exchange, String subject, String reason, Share unauthenticatedLines) {
    if (subject.equals(NO_KNOWN_CALLER)) {
      LinesPerMinute.Admission admission = unauthenticatedLines.lines().admitOne();

      writeHeldBackLines(unauthenticatedLines, admission);

      if (!admission.written()) {
        return;
      }
    }

    LoggingEventBuilder refusalLine = eventLine(Level.WARN, exchange, AUTHN_LOGIN_FAIL)
        .addKeyValue("event.reason", reason);

    namingTheUser(refusalLine, subject).log("A token was refused");
  }

  private void writeRefusedAuthorization(ServerWebExchange exchange, String subject) {
    String requestPath = exchange.getRequest().getPath().value();

    LoggingEventBuilder refusalLine = eventLine(Level.WARN, exchange, AUTHZ_FAIL)
        .addKeyValue("url.path", LogValues.shortened(requestPath));

    namingTheUser(refusalLine, subject).log("An authorization was refused");
  }

  private void writeRefusedInvalidRequest(ServerWebExchange exchange, String subject, String errorCode) {
    LoggingEventBuilder refusalLine = eventLine(Level.INFO, exchange, INPUT_VALIDATION_FAIL)
        .addKeyValue("error.code", errorCode);

    namingTheUser(refusalLine, subject).log("A request was refused as invalid");
  }

  private static LoggingEventBuilder eventLine(Level level, ServerWebExchange exchange, String action) {
    return LOG.atLevel(level)
        .addKeyValue("http.request.id", exchange.getRequest().getId())
        .addKeyValue("event.action", action)
        .addKeyValue("event.outcome", FAILURE);
  }

  private static void writeHeldBackLines(Share unauthenticatedLines, LinesPerMinute.Admission admission) {
    if (admission.heldBackEarlier() == 0) {
      return;
    }

    LOG.atWarn()
        .addKeyValue("event.action", AUTHN_LOGIN_FAIL)
        .addKeyValue("event.reason", unauthenticatedLines.name())
        .addKeyValue("heldBackLines", admission.heldBackEarlier())
        .log("Refused-token lines were held back in an earlier minute");
  }

  private static LoggingEventBuilder namingTheUser(LoggingEventBuilder eventLine, String subject) {
    if (subject.equals(NO_KNOWN_CALLER)) {
      return eventLine;
    }

    return eventLine.addKeyValue("user.id", subject);
  }

  private static Mono<String> subjectOf(ServerWebExchange exchange) {
    return subjectOf(exchange, NO_KNOWN_CALLER);
  }

  private static Mono<String> subjectOf(ServerWebExchange exchange, String subjectWithoutAPrincipal) {
    return exchange.getPrincipal()
        .mapNotNull(Principal::getName)
        .defaultIfEmpty(subjectWithoutAPrincipal);
  }

  private record Share(String name, LinesPerMinute lines) {
  }
}

package io.github.vadimbabich.workspace.web.error;

import java.net.URI;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.logging.StackTracePrinter;
import org.springframework.boot.logging.StandardStackTracePrinter;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;

// Writes the error members as key-value pairs rather than through setCause: Boot's ECS format writes a cause as its
// own error object, and a line with both is dropped by the appender.
@Component
class ServerErrorLog {

  private static final Logger LOG = LoggerFactory.getLogger(ServerErrorLog.class);
  private static final int MESSAGE_MAX_LENGTH = 1_000;
  private static final char REPLACEMENT_CHARACTER = '\uFFFD';

  private final StackTracePrinter stackTracePrinter;

  ServerErrorLog(@Value("${logging.structured.json.stacktrace.max-length}") int stackTraceMaxLength) {
    this.stackTracePrinter = StandardStackTracePrinter.rootFirst().withMaximumLength(stackTraceMaxLength);
  }

  void write(ServerWebExchange exchange, HttpStatusCode status, Throwable failure) {
    Optional<ProblemCondition> condition = conditionOf(failure);
    String errorCode = condition.map(ProblemCondition::code).orElseGet(() -> codeOfStatus(status));
    boolean omitsStackTrace = condition.isPresent() && condition.get().omitsStackTrace();

    LoggingEventBuilder errorLine = LOG.atLevel(levelOf(condition))
        .addKeyValue("http.request.id", exchange.getRequest().getId())
        .addKeyValue("http.response.status_code", status.value())
        .addKeyValue("error.type", failure.getClass().getName())
        .addKeyValue("error.code", errorCode);

    String failureMessage = failure.getMessage();

    if (failureMessage != null) {
      errorLine = errorLine.addKeyValue("error.message", printable(shortened(failureMessage)));
    }

    if (!omitsStackTrace) {
      String stackTrace = stackTracePrinter.printStackTraceToString(failure);

      errorLine = errorLine.addKeyValue("error.stack_trace", printable(stackTrace));
    }

    errorLine.log("A request was answered with a server error");
  }

  private static Level levelOf(Optional<ProblemCondition> condition) {
    if (condition.isPresent() && condition.get().shedsLoad()) {
      return Level.WARN;
    }

    return Level.ERROR;
  }

  private static String printable(String text) {
    StringBuilder printableText = new StringBuilder(text.length());

    for (char character : text.toCharArray()) {
      boolean lineBreakOrTab = character == '\n' || character == '\t';

      if (Character.isISOControl(character) && !lineBreakOrTab) {
        printableText.append(REPLACEMENT_CHARACTER);
      } else {
        printableText.append(character);
      }
    }

    return printableText.toString();
  }

  private static String shortened(String failureMessage) {
    if (failureMessage.length() <= MESSAGE_MAX_LENGTH) {
      return failureMessage;
    }

    return failureMessage.substring(0, MESSAGE_MAX_LENGTH);
  }

  private static Optional<ProblemCondition> conditionOf(Throwable failure) {
    if (!(failure instanceof ErrorResponse errorResponse)) {
      return Optional.empty();
    }

    URI problemType = errorResponse.getBody().getType();

    if (problemType == null) {
      return Optional.empty();
    }

    return ProblemCondition.identifiedBy(problemType);
  }

  private static String codeOfStatus(HttpStatusCode status) {
    HttpStatus knownStatus = HttpStatus.resolve(status.value());

    if (knownStatus == null) {
      return String.valueOf(status.value());
    }

    return knownStatus.name().toLowerCase().replace('_', '-');
  }
}

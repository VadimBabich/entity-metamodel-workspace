package io.github.vadimbabich.workspace.web.error;

import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.logging.StackTracePrinter;
import org.springframework.boot.logging.StandardStackTracePrinter;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

// Writes the error members as key-value pairs rather than through setCause: Boot's ECS format writes a cause as its
// own error object, and a line with both is dropped by the appender.
@Component
class ServerErrorLog {

  private static final Logger LOG = LoggerFactory.getLogger(ServerErrorLog.class);
  private static final char REPLACEMENT_CHARACTER = '\uFFFD';

  private final StackTracePrinter stackTracePrinter;

  ServerErrorLog(@Value("${logging.structured.json.stacktrace.max-length}") int stackTraceMaxLength) {
    this.stackTracePrinter = StandardStackTracePrinter.rootFirst().withMaximumLength(stackTraceMaxLength);
  }

  void write(ServerWebExchange exchange, HttpStatusCode status, Throwable failure) {
    Optional<ProblemCondition> condition = ProblemCodes.conditionOf(failure);
    String errorCode = ProblemCodes.codeOf(failure, status);
    boolean omitsStackTrace = condition.isPresent() && condition.get().omitsStackTrace();

    LoggingEventBuilder errorLine = LOG.atLevel(levelOf(condition))
        .addKeyValue("http.request.id", exchange.getRequest().getId())
        .addKeyValue("http.response.status_code", status.value())
        .addKeyValue("error.type", failure.getClass().getName())
        .addKeyValue("error.code", errorCode);

    String failureMessage = failure.getMessage();

    if (failureMessage != null) {
      errorLine = errorLine.addKeyValue("error.message", printable(LogValues.shortened(failureMessage)));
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
}

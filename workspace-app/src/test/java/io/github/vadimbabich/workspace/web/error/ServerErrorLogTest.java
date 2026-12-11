package io.github.vadimbabich.workspace.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.support.LogCapture;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.ErrorResponseException;

class ServerErrorLogTest {

  private final ServerErrorLog serverErrorLog = new ServerErrorLog(8_000);

  @Test
  void aLoadSheddingRefusalIsAWarningWithoutAStackTrace() {
    ILoggingEvent line = lineLoggedFor(new ProblemConditionException(ProblemCondition.SUBTREE_READS_AT_CAPACITY));

    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(keysOf(line)).contains("error.code").doesNotContain("error.stack_trace");
  }

  @Test
  void anUnavailableIdentityProviderIsAnErrorWithoutAStackTrace() {
    ILoggingEvent line = lineLoggedFor(new ProblemConditionException(ProblemCondition.IDENTITY_PROVIDER_UNAVAILABLE));

    assertThat(line.getLevel()).isEqualTo(Level.ERROR);
    assertThat(keysOf(line)).contains("error.code").doesNotContain("error.stack_trace");
  }

  @Test
  void aServerErrorOfNoProblemConditionIsAnErrorWithItsStackTrace() {
    ILoggingEvent line = lineLoggedFor(new ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE));

    assertThat(line.getLevel()).isEqualTo(Level.ERROR);
    assertThat(keysOf(line)).contains("error.code", "error.stack_trace");
  }

  private ILoggingEvent lineLoggedFor(Throwable failure) {
    MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/top-level-folders"));

    try (LogCapture serverErrorLines = LogCapture.open(ServerErrorLog.class.getName(), Level.WARN)) {
      serverErrorLog.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, failure);

      return serverErrorLines.events().getFirst();
    }
  }

  private static List<String> keysOf(ILoggingEvent line) {
    return line.getKeyValuePairs().stream().map(keyValuePair -> keyValuePair.key).toList();
  }
}

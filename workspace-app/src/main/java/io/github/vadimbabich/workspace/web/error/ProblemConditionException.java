package io.github.vadimbabich.workspace.web.error;

import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.web.ErrorResponseException;

/**
 * A refusal the API answers with one of its problems. It carries only the problem's type and status; the title and
 * detail are filled from the messages when the response is written.
 */
public class ProblemConditionException extends ErrorResponseException {

  static final String ERRORS = "errors";

  public ProblemConditionException(ProblemCondition condition) {
    super(condition.status());
    getBody().setType(condition.type());
  }

  /** A refusal naming what in the request was invalid, in the problem's {@code errors} member. */
  public static ProblemConditionException invalidAt(ProblemCondition condition, InvalidInput invalidPart) {
    ProblemConditionException refusal = new ProblemConditionException(condition);

    refusal.getBody().setProperty(ERRORS, List.of(invalidPart));

    return refusal;
  }

  /** A refusal that tells the client, in a {@code Retry-After} header of whole seconds, when to try again. */
  public static ProblemConditionException retryableAfter(ProblemCondition condition, Duration wait) {
    ProblemConditionException refusal = new ProblemConditionException(condition);
    String waitInSeconds = String.valueOf(wait.toSeconds());

    refusal.getHeaders().set(HttpHeaders.RETRY_AFTER, waitInSeconds);

    return refusal;
  }
}

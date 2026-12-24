package io.github.vadimbabich.workspace.web.error;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.web.ErrorResponseException;

/**
 * A refusal the API answers with one of its problems. It carries only the problem's type and status; the title and
 * detail are filled from the messages when the response is written.
 */
public class ProblemConditionException extends ErrorResponseException {

  static final String ERRORS = "errors";

  public ProblemConditionException(ProblemCondition condition) {
    this(condition, null);
  }

  /** The cause is logged with a server error and never sent. */
  public ProblemConditionException(ProblemCondition condition, @Nullable Throwable cause) {
    super(condition.status(), cause);
    getBody().setType(condition.type());
  }

  public boolean is(ProblemCondition condition) {
    return condition.type().equals(getBody().getType());
  }

  public static ProblemConditionException invalidAt(ProblemCondition condition, InvalidInput invalidPart) {
    ProblemConditionException refusal = new ProblemConditionException(condition);

    refusal.getBody().setProperty(ERRORS, List.of(invalidPart));

    return refusal;
  }

  /** A refusal that tells the client, in a {@code Retry-After} header of whole seconds, when to try again. */
  public static ProblemConditionException retryableAfter(ProblemCondition condition, Duration wait) {
    return retryableAfter(condition, wait, null);
  }

  public static ProblemConditionException retryableAfter(
      ProblemCondition condition, Duration wait, @Nullable Throwable cause) {
    ProblemConditionException refusal = new ProblemConditionException(condition, cause);
    String waitInSeconds = String.valueOf(wait.toSeconds());

    refusal.getHeaders().set(HttpHeaders.RETRY_AFTER, waitInSeconds);

    return refusal;
  }
}

package io.github.vadimbabich.workspace.web.error;

import org.springframework.web.ErrorResponseException;

/**
 * A refusal the API answers with one of its problems. It carries only the problem's type and status; the title and
 * detail are filled from the messages when the response is written.
 */
public class ProblemConditionException extends ErrorResponseException {

  public ProblemConditionException(ProblemCondition condition) {
    super(condition.status());
    getBody().setType(condition.type());
  }
}

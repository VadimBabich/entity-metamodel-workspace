package io.github.vadimbabich.workspace.web.error;

import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;

final class ProblemCodes {

  private ProblemCodes() {
  }

  static String codeOf(Throwable failure, HttpStatusCode status) {
    Optional<ProblemCondition> condition = conditionOf(failure);

    if (condition.isEmpty()) {
      return codeOfStatus(status);
    }

    return condition.get().code();
  }

  static String codeOf(ProblemDetail answeredProblem) {
    Optional<ProblemCondition> condition = ProblemCondition.namedBy(answeredProblem);

    if (condition.isEmpty()) {
      return codeOfStatus(HttpStatusCode.valueOf(answeredProblem.getStatus()));
    }

    return condition.get().code();
  }

  private static String codeOfStatus(HttpStatusCode status) {
    HttpStatus knownStatus = HttpStatus.resolve(status.value());

    if (knownStatus == null) {
      return String.valueOf(status.value());
    }

    return knownStatus.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  static Optional<ProblemCondition> conditionOf(Throwable failure) {
    if (!(failure instanceof ErrorResponse errorResponse)) {
      return Optional.empty();
    }

    return ProblemCondition.namedBy(errorResponse.getBody());
  }
}

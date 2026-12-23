package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import io.r2dbc.postgresql.api.PostgresqlException;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import reactor.core.publisher.Mono;

final class NameRefusals {

  private static final String ASSIGNED_CHARACTERS_RULE = "node_name_assigned_check";

  private NameRefusals() {
  }

  static <T> Mono<T> translated(Mono<T> write, long folderId, String name) {
    return write.onErrorMap(
        DataIntegrityViolationException.class,
        violation -> refusalOf(violation, folderId, name));
  }

  private static Throwable refusalOf(DataIntegrityViolationException violation, long folderId, String name) {
    if (violation instanceof DuplicateKeyException) {
      return new NameTakenException(folderId, name, violation);
    }

    if (ASSIGNED_CHARACTERS_RULE.equals(constraintBrokenBy(violation))) {
      return new ProblemConditionException(ProblemCondition.INVALID_NAME);
    }

    return violation;
  }

  private static String constraintBrokenBy(DataIntegrityViolationException violation) {
    Throwable databaseError = NestedExceptionUtils.getMostSpecificCause(violation);

    if (!(databaseError instanceof PostgresqlException refusal)) {
      return "";
    }

    return refusal.getErrorDetails().getConstraintName().orElse("");
  }
}

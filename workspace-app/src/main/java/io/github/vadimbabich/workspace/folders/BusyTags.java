package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import io.r2dbc.postgresql.api.PostgresqlException;
import java.time.Duration;
import org.springframework.core.NestedExceptionUtils;
import reactor.core.publisher.Mono;

final class BusyTags {

  static final String LOCK_NOT_AVAILABLE = "55P03";

  private static final Duration RETRY_AFTER = Duration.ofSeconds(1);

  private BusyTags() {
  }

  // Only the lock on a company's tags has a timeout, so this state can mean nothing else.
  static <T> Mono<T> refusedWhileBusy(Mono<T> change) {
    return change.onErrorMap(BusyTags::waitedTooLong, BusyTags::retryableRefusal);
  }

  private static boolean waitedTooLong(Throwable failure) {
    Throwable databaseError = NestedExceptionUtils.getMostSpecificCause(failure);

    if (!(databaseError instanceof PostgresqlException refusal)) {
      return false;
    }

    return LOCK_NOT_AVAILABLE.equals(refusal.getErrorDetails().getCode());
  }

  private static ProblemConditionException retryableRefusal(Throwable lockNotHad) {
    return ProblemConditionException.retryableAfter(ProblemCondition.TAGS_BUSY, RETRY_AFTER, lockNotHad);
  }
}

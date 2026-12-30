package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.jspecify.annotations.Nullable;

public final class RequestedTimes {

  // PostgreSQL refuses a later timestamptz with an error. A time before its range needs no check: the driver sends it
  // as -infinity.
  private static final Instant LATEST_STORABLE_TIME = Instant.parse("+294276-12-31T23:59:59.999999Z");

  private RequestedTimes() {
  }

  public static @Nullable Instant instantOf(@Nullable OffsetDateTime requestedTime) {
    if (requestedTime == null) {
      return null;
    }

    Instant requestedInstant = requestedTime.toInstant();

    if (requestedInstant.isAfter(LATEST_STORABLE_TIME)) {
      throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    }

    return requestedInstant;
  }
}

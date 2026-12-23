package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.SqlStates.DEADLOCK_DETECTED;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.operations.OperationService;
import io.r2dbc.postgresql.api.ErrorDetails;
import io.r2dbc.postgresql.api.PostgresqlException;
import io.r2dbc.postgresql.message.backend.Field;
import io.r2dbc.postgresql.message.backend.Field.FieldType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.TransactionSystemException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("The schedule of the trash purge")
class TrashPurgeScheduleTest {

  private static final Duration RETENTION = Duration.ofDays(30);
  private static final int PURGES_PER_RUN = 100;
  private static final long COMPANY = 1;
  private static final Instant FIRST_RUN = Instant.parse("2026-01-31T00:00:00Z");
  private static final Instant SECOND_RUN = Instant.parse("2026-01-31T01:00:00Z");

  private final TrashSweepService sweep = mock(TrashSweepService.class);
  private final OperationService operations = mock(OperationService.class);
  private final Clock clock = mock(Clock.class);
  private final TrashPurgeSchedule schedule = new TrashPurgeSchedule(
      sweep, operations, new TrashProperties(RETENTION, PURGES_PER_RUN), clock);

  @Test
  @DisplayName("each run counts the retention from its own time, though every run subscribes to the same publisher")
  void eachRunCountsTheRetentionFromItsOwnTime() {
    when(clock.instant()).thenReturn(FIRST_RUN, SECOND_RUN);
    when(sweep.companiesHoldingTrashOlderThan(any())).thenReturn(Mono.just(List.of()));
    Mono<Void> scheduledPurge = schedule.purgeExpiredItems();

    StepVerifier.create(scheduledPurge).verifyComplete();
    StepVerifier.create(scheduledPurge).verifyComplete();

    verify(sweep).companiesHoldingTrashOlderThan(FIRST_RUN.minus(RETENTION));
    verify(sweep).companiesHoldingTrashOlderThan(SECOND_RUN.minus(RETENTION));
  }

  @Test
  @DisplayName("an accepted purge stays pending when the deadlock lies below more than one wrapping exception")
  void anAcceptedPurgeStaysPendingWhenTheDeadlockIsWrappedTwice() {
    Operation pendingPurge = new Operation(
        7L, COMPANY, Operation.PURGE, Operation.PENDING, 42L, FIRST_RUN, "alice", FIRST_RUN, null, null);
    CannotAcquireLockException lockRefused = new CannotAcquireLockException("lock", new Deadlock());
    TransactionSystemException wrappedTwice = new TransactionSystemException("commit", lockRefused);

    when(operations.companiesWithPendingOperations()).thenReturn(Mono.just(List.of(COMPANY)));
    when(operations.oldestPendingIn(COMPANY, PURGES_PER_RUN)).thenReturn(Mono.just(List.of(pendingPurge)));
    when(sweep.purgeAccepted(pendingPurge)).thenReturn(Mono.error(wrappedTwice));

    StepVerifier.create(schedule.purgeAcceptedItems()).verifyComplete();

    verify(operations, never()).brokeDown(any());
  }

  private static final class Deadlock extends RuntimeException implements PostgresqlException {

    @Override
    public ErrorDetails getErrorDetails() {
      return new ErrorDetails(List.of(
          new Field(FieldType.CODE, DEADLOCK_DETECTED),
          new Field(FieldType.MESSAGE, "deadlock detected"),
          new Field(FieldType.SEVERITY_LOCALIZED, "ERROR")));
    }
  }
}

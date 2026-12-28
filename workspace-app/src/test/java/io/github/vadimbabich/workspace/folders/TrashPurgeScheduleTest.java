package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.SqlStates.DEADLOCK_DETECTED;
import static io.github.vadimbabich.workspace.support.SqlStates.FOREIGN_KEY_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.LOCK_NOT_AVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.operations.OperationService;
import io.github.vadimbabich.workspace.support.LogCapture;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

  private static final String CONNECTION_FAILURE = "08006";
  private static final String CONNECTION_NOT_OPENED = "08003";
  private static final String SERVER_SHUTTING_DOWN = "57P01";
  private static final String SERVER_CRASHED = "57P02";
  private static final String SERVER_NOT_READY = "57P03";
  private static final String QUERY_CANCELED = "57014";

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

  @ParameterizedTest
  @ValueSource(strings = {
      DEADLOCK_DETECTED, LOCK_NOT_AVAILABLE, CONNECTION_FAILURE, CONNECTION_NOT_OPENED, SERVER_SHUTTING_DOWN,
      SERVER_CRASHED, SERVER_NOT_READY})
  @DisplayName("an accepted purge stays pending when a deadlock, a lock not had in time or a lost connection lies "
      + "below two wrappers")
  void anAcceptedPurgeStaysPendingWhenTheInterruptionIsWrappedTwice(String sqlState) {
    acceptedPurgeFailingWith(sqlState);

    StepVerifier.create(schedule.purgeAcceptedItems()).verifyComplete();

    verify(operations, never()).brokeDown(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {FOREIGN_KEY_VIOLATION, QUERY_CANCELED})
  @DisplayName("an accepted purge is marked failed when the database refused or cancelled it on a live connection")
  void anAcceptedPurgeIsMarkedFailedWhenTheConnectionWasNotLost(String sqlState) {
    Operation pendingPurge = acceptedPurgeFailingWith(sqlState);
    when(operations.brokeDown(pendingPurge)).thenReturn(Mono.empty());

    StepVerifier.create(schedule.purgeAcceptedItems()).verifyComplete();

    verify(operations).brokeDown(pendingPurge);
  }

  @Test
  @DisplayName("an expired item whose purge did not get the company's tags in time is named in a warning, not an "
      + "error")
  void anExpiredItemWhosePurgeWasInterruptedIsAWarning() {
    PurgeableItem expiredItem = new PurgeableItem(42L, COMPANY, FIRST_RUN.minus(RETENTION), false);
    CannotAcquireLockException lockRefused =
        new CannotAcquireLockException("lock", new DatabaseFailure(LOCK_NOT_AVAILABLE));

    when(clock.instant()).thenReturn(FIRST_RUN);
    when(sweep.companiesHoldingTrashOlderThan(any())).thenReturn(Mono.just(List.of(COMPANY)));
    when(sweep.longestTrashedIn(eq(COMPANY), any())).thenReturn(Mono.just(List.of(expiredItem)));
    when(sweep.purgeExpired(eq(expiredItem), any())).thenReturn(Mono.error(lockRefused));

    try (LogCapture log = LogCapture.open(TrashPurgeSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.purgeExpiredItems()).verifyComplete();

      assertThat(log.events())
          .singleElement()
          .satisfies(line -> assertThat(line.getLevel()).isEqualTo(Level.WARN));
    }
  }

  private Operation acceptedPurgeFailingWith(String sqlState) {
    Operation pendingPurge = new Operation(
        7L, COMPANY, Operation.PURGE, Operation.PENDING, 42L, FIRST_RUN, "alice", FIRST_RUN, null, null);
    CannotAcquireLockException lockRefused = new CannotAcquireLockException("lock", new DatabaseFailure(sqlState));
    TransactionSystemException wrappedTwice = new TransactionSystemException("commit", lockRefused);

    when(operations.companiesWithPendingOperations()).thenReturn(Mono.just(List.of(COMPANY)));
    when(operations.oldestPendingIn(COMPANY, PURGES_PER_RUN)).thenReturn(Mono.just(List.of(pendingPurge)));
    when(sweep.purgeAccepted(pendingPurge)).thenReturn(Mono.error(wrappedTwice));

    return pendingPurge;
  }

  private static final class DatabaseFailure extends RuntimeException implements PostgresqlException {

    private final String sqlState;

    private DatabaseFailure(String sqlState) {
      this.sqlState = sqlState;
    }

    @Override
    public ErrorDetails getErrorDetails() {
      return new ErrorDetails(List.of(
          new Field(FieldType.CODE, sqlState),
          new Field(FieldType.MESSAGE, "the statement was stopped"),
          new Field(FieldType.SEVERITY_LOCALIZED, "ERROR")));
    }
  }
}

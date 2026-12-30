package io.github.vadimbabich.workspace.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.audit.AuditMonthsService.Step;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.support.SqlStates;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.r2dbc.spi.R2dbcTransientResourceException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("The daily run that creates and drops months of the audit trail")
class AuditMonthsScheduleTest {

  private static final Instant STARTED_AT = Instant.parse("2026-12-30T12:00:00Z");
  private static final Instant RUN_AT = STARTED_AT.plusSeconds(60);
  private static final LocalDate FIRST_KEPT = LocalDate.parse("2025-12-01");
  private static final String NO_SUCCESS_SINCE_THE_START =
      "workspace_audit_months_last_success_timestamp_seconds " + (double) STARTED_AT.getEpochSecond();
  private static final String SUCCESS_OF_THE_RUN =
      "workspace_audit_months_last_success_timestamp_seconds " + (double) RUN_AT.getEpochSecond();

  private final AuditMonthsService months = mock(AuditMonthsService.class);
  private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
  private final Clock clock = mock(Clock.class);
  private AuditMonthsSchedule schedule;

  @BeforeEach
  void startTheApplication() {
    when(clock.instant()).thenReturn(STARTED_AT);
    schedule = scheduleKeeping(Period.ofMonths(12));
    when(clock.instant()).thenReturn(RUN_AT);

    when(months.monthsAhead()).thenReturn(Mono.just(117)).thenReturn(Mono.just(119));
    when(months.createNextMissingMonth()).thenReturn(Mono.just(Step.NOTHING_LEFT));
    when(months.dropOldestMonthBefore(any())).thenReturn(Mono.just(Step.NOTHING_LEFT));
  }

  @Test
  @DisplayName("measures, creates until nothing is missing, drops until nothing is expired, and measures again")
  void createsBeforeItDrops() {
    when(months.createNextMissingMonth())
        .thenReturn(Mono.just(Step.CHANGED_A_MONTH))
        .thenReturn(Mono.just(Step.CHANGED_A_MONTH))
        .thenReturn(Mono.just(Step.NOTHING_LEFT));
    when(months.dropOldestMonthBefore(FIRST_KEPT))
        .thenReturn(Mono.just(Step.CHANGED_A_MONTH))
        .thenReturn(Mono.just(Step.NOTHING_LEFT));

    run();

    InOrder calls = inOrder(months);
    calls.verify(months).monthsAhead();
    calls.verify(months, times(3)).createNextMissingMonth();
    calls.verify(months, times(2)).dropOldestMonthBefore(FIRST_KEPT);
    calls.verify(months).monthsAhead();
    calls.verifyNoMoreInteractions();
    assertThat(series()).containsExactlyInAnyOrder(SUCCESS_OF_THE_RUN, "workspace_audit_months_ahead 119.0");
  }

  @ParameterizedTest(name = "at {0}, keeping {1}: from {2}")
  @CsvSource({
      "2026-12-31T23:59:59Z, P12M, 2025-12-01",
      "2027-01-01T00:00:00Z, P12M, 2026-01-01",
      "2027-03-31T12:00:00Z, P1M, 2027-02-01"})
  @DisplayName("the first month kept is the one that holds now less the retention, in UTC")
  void keepsTheMonthThatHoldsTheEndOfTheRetention(Instant now, Period retention, LocalDate firstKept) {
    when(clock.instant()).thenReturn(now);

    StepVerifier.create(scheduleKeeping(retention).maintainMonths()).verifyComplete();

    verify(months).dropOldestMonthBefore(firstKept);
  }

  @Test
  @DisplayName("before the first run there is no series of the months ahead: a 0 would be an alarm")
  void showsNoMonthsBeforeTheFirstRun() {
    assertThat(series()).containsExactly(NO_SUCCESS_SINCE_THE_START);
  }

  @Test
  @DisplayName("an instance that does not get the lock shows the months, claims no success and logs nothing")
  void endsWhileAnotherInstanceWorks() {
    when(months.createNextMissingMonth()).thenReturn(Mono.just(Step.LEFT_TO_ANOTHER_INSTANCE));

    assertThat(linesOfTheRun()).isEmpty();

    verify(months, never()).dropOldestMonthBefore(any());
    verify(months).monthsAhead();
    assertThat(series())
        .containsExactlyInAnyOrder(NO_SUCCESS_SINCE_THE_START, "workspace_audit_months_ahead 117.0");
  }

  @Test
  @DisplayName("a lock lost between two months ends the run without a success too")
  void endsWhenAnotherInstanceTakesOver() {
    when(months.dropOldestMonthBefore(any())).thenReturn(Mono.just(Step.LEFT_TO_ANOTHER_INSTANCE));

    assertThat(linesOfTheRun()).isEmpty();

    assertThat(series()).contains(NO_SUCCESS_SINCE_THE_START);
  }

  @Test
  @DisplayName("a drop that an open change kept waiting ends the run with a warning")
  void aLockTimeoutEndsTheRunWithAWarning() {
    when(months.dropOldestMonthBefore(any())).thenReturn(Mono.error(lockTimeout()));

    assertThat(linesOfTheRun()).containsExactly("WARN " + CannotAcquireLockException.class.getName());

    verify(months).dropOldestMonthBefore(any());
    assertThat(series()).contains(NO_SUCCESS_SINCE_THE_START);
  }

  @ParameterizedTest
  @MethodSource("failuresOtherThanALockTimeout")
  @DisplayName("any other failure is an error, and the last success stays")
  void anotherFailureIsAnError(RuntimeException failure) {
    run();
    when(clock.instant()).thenReturn(RUN_AT.plus(Duration.ofDays(1)));
    when(months.createNextMissingMonth()).thenReturn(Mono.error(failure));

    assertThat(linesOfTheRun()).containsExactly("ERROR " + failure.getClass().getName());

    assertThat(series()).contains(SUCCESS_OF_THE_RUN);
  }

  @Test
  @DisplayName("a call whose connection goes silent ends the run, or no later run would start")
  void aSilentConnectionEndsTheRun() {
    when(months.createNextMissingMonth()).thenReturn(Mono.never());

    try (LogCapture log = LogCapture.open(AuditMonthsSchedule.class.getName(), Level.WARN)) {
      StepVerifier.withVirtualTime(schedule::maintainMonths)
          .thenAwait(Duration.ofMinutes(1))
          .expectComplete()
          .verify(Duration.ofSeconds(5));

      assertThat(log.events()).singleElement().satisfies(line ->
          assertThat(LogCapture.keyValueOf(line, "error.type")).isEqualTo(TimeoutException.class.getName()));
    }
  }

  private AuditMonthsSchedule scheduleKeeping(Period retention) {
    return new AuditMonthsSchedule(
        months, new AuditMonthsGauges(registry, clock), new AuditProperties(retention), clock);
  }

  private void run() {
    StepVerifier.create(schedule.maintainMonths()).verifyComplete();
  }

  private List<String> linesOfTheRun() {
    try (LogCapture log = LogCapture.open(AuditMonthsSchedule.class.getName(), Level.INFO)) {
      run();

      return log.events().stream()
          .map(line -> line.getLevel() + " " + LogCapture.keyValueOf(line, "error.type"))
          .toList();
    }
  }

  private static List<RuntimeException> failuresOtherThanALockTimeout() {
    return List.of(
        new QueryTimeoutException("canceled"),
        new CannotAcquireLockException("deadlock", new R2dbcTransientResourceException(
            "deadlock detected", SqlStates.DEADLOCK_DETECTED)));
  }

  private static CannotAcquireLockException lockTimeout() {
    return new CannotAcquireLockException("canceled", new R2dbcTransientResourceException(
        "canceling statement due to lock timeout", SqlStates.LOCK_NOT_AVAILABLE));
  }

  private List<String> series() {
    return registry.scrape().lines().filter(line -> line.startsWith("workspace_")).toList();
  }
}

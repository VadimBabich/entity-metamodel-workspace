package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.audit.AuditMonthsService.Step;
import io.r2dbc.spi.R2dbcException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Every instance runs the job and measures the months; a lock lets one of them change any.
@Component
class AuditMonthsSchedule {

  private static final String INTERVAL = "24h";
  private static final String FIRST_RUN_AFTER = "1m";
  // The driver has no timeout of its own, and the database's 20 s cannot reach a connection that went silent.
  private static final Duration LONGEST_CALL = Duration.ofSeconds(30);
  private static final String LOCK_NOT_AVAILABLE = "55P03";
  private static final Logger LOG = LoggerFactory.getLogger(AuditMonthsSchedule.class);

  private final AuditMonthsService months;
  private final AuditMonthsGauges gauges;
  private final AuditProperties properties;
  private final Clock clock;

  AuditMonthsSchedule(
      AuditMonthsService months, AuditMonthsGauges gauges, AuditProperties properties, Clock clock) {
    this.months = months;
    this.gauges = gauges;
    this.properties = properties;
    this.clock = clock;
  }

  @Scheduled(initialDelayString = FIRST_RUN_AFTER, fixedDelayString = INTERVAL)
  Mono<Void> maintainMonths() {
    return Mono.fromSupplier(this::firstMonthKept)
        .flatMap(this::maintainedFrom)
        .onErrorResume(AuditMonthsSchedule::isLockTimeout, AuditMonthsSchedule::endedByAnOpenChange)
        .onErrorResume(Exception.class, AuditMonthsSchedule::brokenDown);
  }

  private LocalDate firstMonthKept() {
    LocalDate endOfTheRetention = clock.instant().atZone(ZoneOffset.UTC)
        .minus(properties.retention())
        .toLocalDate();

    return endOfTheRetention.withDayOfMonth(1);
  }

  // Creates first, so a drop that gives up holds back no month the trail needs.
  private Mono<Void> maintainedFrom(LocalDate firstKept) {
    Mono<Step> everyMonthCreated = repeatedWhileAMonthChanges(months::createNextMissingMonth);
    Mono<Step> everyExpiredMonthDropped = repeatedWhileAMonthChanges(() -> months.dropOldestMonthBefore(firstKept));

    return monthsAheadShown()
        .then(everyMonthCreated)
        .filter(Step.NOTHING_LEFT::equals)
        .flatMap(_ -> everyExpiredMonthDropped)
        .filter(Step.NOTHING_LEFT::equals)
        .flatMap(_ -> successShown());
  }

  private static Mono<Step> repeatedWhileAMonthChanges(Supplier<Mono<Step>> nextStep) {
    return Mono.defer(nextStep)
        .timeout(LONGEST_CALL)
        .repeat()
        .takeUntil(step -> step != Step.CHANGED_A_MONTH)
        .last();
  }

  private Mono<Void> monthsAheadShown() {
    return Mono.defer(months::monthsAhead)
        .timeout(LONGEST_CALL)
        .flatMap(monthsAhead -> Mono.fromRunnable(() -> gauges.showMonthsAhead(monthsAhead)));
  }

  private Mono<Void> successShown() {
    return monthsAheadShown()
        .then(Mono.fromRunnable(gauges::showSuccess));
  }

  private static boolean isLockTimeout(Throwable failure) {
    Throwable databaseError = NestedExceptionUtils.getMostSpecificCause(failure);

    if (!(databaseError instanceof R2dbcException refusal)) {
      return false;
    }

    return LOCK_NOT_AVAILABLE.equals(refusal.getSqlState());
  }

  private static Mono<Void> endedByAnOpenChange(Throwable lockTimeout) {
    failureLine(Level.WARN, lockTimeout)
        .log("An open change kept the months of the audit trail from being maintained; the next run tries again");

    return Mono.empty();
  }

  private static Mono<Void> brokenDown(Exception failure) {
    failureLine(Level.ERROR, failure)
        .log("The months of the audit trail could not be maintained; past the last one every change fails");

    return Mono.empty();
  }

  private static LoggingEventBuilder failureLine(Level level, Throwable failure) {
    return LOG.atLevel(level)
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString);
  }
}

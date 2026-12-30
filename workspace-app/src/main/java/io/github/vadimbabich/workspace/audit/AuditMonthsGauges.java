package io.github.vadimbabich.workspace.audit;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

// What the alert AuditMonthsNotMaintained reads. A scrape never waits for the database.
@Component
class AuditMonthsGauges {

  private static final int NOT_MEASURED = -1;

  private final MeterRegistry meters;
  private final Clock clock;
  private final AtomicInteger monthsAhead = new AtomicInteger(NOT_MEASURED);

  // The start until the first success: the alert then waits its two days from there.
  private volatile Instant lastSuccess;

  AuditMonthsGauges(MeterRegistry meters, Clock clock) {
    this.meters = meters;
    this.clock = clock;
    this.lastSuccess = clock.instant();

    Gauge.builder("workspace.audit.months.last.success.timestamp", this, gauges -> gauges.lastSuccess.getEpochSecond())
        .description("When the months of the audit trail were last maintained, or when the application started")
        .baseUnit("seconds")
        .register(meters);
  }

  void showSuccess() {
    lastSuccess = clock.instant();
  }

  // Registered with the first measurement: a 0 shown before it would raise the alert.
  void showMonthsAhead(int measuredMonths) {
    int shownBefore = monthsAhead.getAndSet(measuredMonths);

    if (shownBefore == NOT_MEASURED) {
      Gauge.builder("workspace.audit.months.ahead", monthsAhead, AtomicInteger::doubleValue)
          .description("Months after the current one that the audit trail has without a gap")
          .register(meters);
    }
  }
}

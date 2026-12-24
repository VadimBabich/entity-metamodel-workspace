package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Every instance runs the job; a lock lets one of them work.
@Component
class OrphanSweepSchedule {

  private static final String INTERVAL = "${" + OrphanSweepProperties.PREFIX + ".interval:24h}";
  private static final String FIRST_RUN_AFTER = "${" + OrphanSweepProperties.PREFIX + ".first-run-after:10m}";
  private static final Logger LOG = LoggerFactory.getLogger(OrphanSweepSchedule.class);

  private final OrphanSweepService sweep;
  private final OrphanSweepProperties properties;
  private final Clock clock;

  OrphanSweepSchedule(OrphanSweepService sweep, OrphanSweepProperties properties, Clock clock) {
    this.sweep = sweep;
    this.properties = properties;
    this.clock = clock;
  }

  @Scheduled(initialDelayString = FIRST_RUN_AFTER, fixedDelayString = INTERVAL)
  Mono<Void> sweepOrphans() {
    if (!properties.enabled()) {
      return Mono.empty();
    }

    return Mono.fromSupplier(this::endOfTheGracePeriod)
        .flatMap(sweep::sweepUnlessAnotherRuns)
        .doOnNext(OrphanSweepSchedule::logReport)
        .then()
        .onErrorResume(ProblemConditionException.class, OrphanSweepSchedule::endedByTheStore);
  }

  private Instant endOfTheGracePeriod() {
    return clock.instant().minus(properties.gracePeriod());
  }

  private static void logReport(SweepReport report) {
    LOG.atInfo()
        .addKeyValue("deletedObjects", report.deletedObjects())
        .addKeyValue("foreignObjects", report.foreignObjects())
        .addKeyValue("abortedUploads", report.abortedUploads())
        .addKeyValue("rowsWithoutTheirBytes", report.rowsWithoutTheirBytes())
        .log("The sweep of objects no row names has run");
  }

  private static Mono<Void> endedByTheStore(ProblemConditionException failure) {
    LOG.atWarn()
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", () -> String.valueOf(failure.getCause()))
        .log("The content store ended the sweep of objects no row names; the next run starts again");

    return Mono.empty();
  }
}

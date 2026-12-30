package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.config.StorageCounterRepair.CorrectedCounter;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Every instance runs the job, without a lock: a second repair waits for the company's counter and then finds nothing.
@Component
class StorageRepairSchedule {

  private static final String INTERVAL = "${workspace.quota.repair.interval:24h}";
  private static final String FIRST_RUN_AFTER = "${workspace.quota.repair.first-run-after:10m}";
  // The driver has no timeout of its own, and the database's 20 s cannot reach a connection that went silent.
  private static final Duration LONGEST_CALL = Duration.ofSeconds(30);
  private static final Logger LOG = LoggerFactory.getLogger(StorageRepairSchedule.class);

  private final StorageRepairService repairs;

  StorageRepairSchedule(StorageRepairService repairs) {
    this.repairs = repairs;
  }

  @Scheduled(initialDelayString = FIRST_RUN_AFTER, fixedDelayString = INTERVAL)
  Mono<Void> repairCounters() {
    return repairs.companyIds()
        .timeout(LONGEST_CALL)
        .flatMapIterable(companyIds -> companyIds)
        .concatMap(this::repairedOrLeft)
        .then();
  }

  // Any failure: otherwise one company would keep the others from their repair.
  private Mono<Void> repairedOrLeft(long companyId) {
    return repairs.repair(companyId)
        .timeout(LONGEST_CALL)
        .doOnNext(correctedCounters -> logCorrections(companyId, correctedCounters))
        .then()
        .onErrorResume(Exception.class, failure -> leftForTheNextRun(companyId, failure));
  }

  private static void logCorrections(long companyId, List<CorrectedCounter> correctedCounters) {
    for (CorrectedCounter corrected : correctedCounters) {
      LoggingEventBuilder correctionLine = LOG.atWarn()
          .addKeyValue("companyId", companyId)
          .addKeyValue("recordedBytes", corrected.recordedBytes())
          .addKeyValue("actualBytes", corrected.actualBytes());

      if (corrected.subject().isPresent()) {
        correctionLine = correctionLine.addKeyValue("user.id", corrected.subject().get());
      }

      correctionLine.log("A storage counter differed from the stored versions and was corrected");
    }
  }

  private static Mono<Void> leftForTheNextRun(long companyId, Exception failure) {
    LOG.atWarn()
        .addKeyValue("companyId", companyId)
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("A company's storage counters could not be compared; they stay as they are until the next run");

    return Mono.empty();
  }
}

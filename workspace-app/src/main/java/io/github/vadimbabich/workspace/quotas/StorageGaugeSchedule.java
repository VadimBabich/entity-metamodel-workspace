package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.domain.CompanyStorageFigures;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Every instance runs the job, because each answers scrapes of its own.
@Component
class StorageGaugeSchedule {

  private static final String INTERVAL = "${" + StorageGaugeProperties.PREFIX + ".interval}";
  // The driver has no timeout of its own, and the database's 20 s cannot reach a connection that went silent.
  private static final Duration LONGEST_REFRESH = Duration.ofSeconds(30);
  private static final Logger LOG = LoggerFactory.getLogger(StorageGaugeSchedule.class);

  private final StorageFigureService figures;
  private final StorageGauges gauges;
  private final MeterRegistry meters;
  private final Timer successfulRefreshes;
  private final Timer failedRefreshes;

  StorageGaugeSchedule(StorageFigureService figures, StorageGauges gauges, MeterRegistry meters) {
    this.figures = figures;
    this.gauges = gauges;
    this.meters = meters;
    this.successfulRefreshes = refreshesWith("success", meters);
    this.failedRefreshes = refreshesWith("failure", meters);
  }

  @Scheduled(fixedDelayString = INTERVAL)
  Mono<Void> refreshGauges() {
    return Mono.defer(this::timedRefresh);
  }

  private Mono<Void> timedRefresh() {
    Timer.Sample run = Timer.start(meters);

    return figures.figuresOfEveryCompany()
        .timeout(LONGEST_REFRESH)
        .flatMap(this::shown)
        .doOnSuccess(_ -> run.stop(successfulRefreshes))
        .doOnError(_ -> run.stop(failedRefreshes))
        .onErrorResume(Exception.class, StorageGaugeSchedule::lastFiguresKept);
  }

  private static Timer refreshesWith(String outcome, MeterRegistry meters) {
    return Timer.builder("workspace.usage.refresh")
        .description("Runs of the job that refreshes the storage gauges")
        .tag("outcome", outcome)
        .register(meters);
  }

  private Mono<Void> shown(List<CompanyStorageFigures> companies) {
    return Mono.fromRunnable(() -> gauges.show(companies));
  }

  private static Mono<Void> lastFiguresKept(Exception failure) {
    LOG.atWarn()
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("The storage gauges could not be refreshed; they keep their last figures until the next run");

    return Mono.empty();
  }
}

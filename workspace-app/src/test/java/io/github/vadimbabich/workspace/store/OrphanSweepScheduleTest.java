package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.config.JobLocks;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("The scheduled sweep of objects no row names")
class OrphanSweepScheduleTest {

  private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
  private static final Duration GRACE_PERIOD = Duration.ofDays(7);

  private final OrphanSweepService sweep = mock(OrphanSweepService.class);
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

  @Test
  @DisplayName("spares what is younger than the grace period, and reports what it did")
  void sparesWhatIsYoungerThanTheGracePeriod() {
    when(sweep.sweepUnlessAnotherRuns(any())).thenReturn(Mono.just(new SweepReport(3, 2, 1, 4)));

    try (LogCapture log = LogCapture.open(OrphanSweepSchedule.class.getName(), Level.INFO)) {
      StepVerifier.create(scheduleWith(sweepThatIs(true)).sweepOrphans()).verifyComplete();

      assertThat(log.events()).singleElement().satisfies(report -> {
        assertThat(LogCapture.keyValueOf(report, "deletedObjects")).isEqualTo("3");
        assertThat(LogCapture.keyValueOf(report, "foreignObjects")).isEqualTo("2");
        assertThat(LogCapture.keyValueOf(report, "abortedUploads")).isEqualTo("1");
        assertThat(LogCapture.keyValueOf(report, "rowsWithoutTheirBytes")).isEqualTo("4");
      });
    }

    verify(sweep).sweepUnlessAnotherRuns(NOW.minus(GRACE_PERIOD));
  }

  @Test
  @DisplayName("switched off, it asks neither the store nor the database")
  void switchedOffItDoesNothing() {
    StepVerifier.create(scheduleWith(sweepThatIs(false)).sweepOrphans()).verifyComplete();

    verifyNoInteractions(sweep);
  }

  @Test
  void aStoreThatIsAwayEndsTheRunWithoutAFailure() {
    when(sweep.sweepUnlessAnotherRuns(any())).thenReturn(
        Mono.error(new ProblemConditionException(ProblemCondition.CONTENT_STORE_UNAVAILABLE)));

    StepVerifier.create(scheduleWith(sweepThatIs(true)).sweepOrphans()).verifyComplete();
  }

  @Test
  void whileAnotherSweepRunsNothingIsReported() {
    when(sweep.sweepUnlessAnotherRuns(any())).thenReturn(Mono.empty());

    try (LogCapture log = LogCapture.open(OrphanSweepSchedule.class.getName(), Level.INFO)) {
      StepVerifier.create(scheduleWith(sweepThatIs(true)).sweepOrphans()).verifyComplete();

      assertThat(log.events()).isEmpty();
    }
  }

  @Test
  @DisplayName("by default the sweep is on, spares seven days and deletes a thousand objects a run")
  void theDefaultsSpareSevenDays() {
    OrphanSweepProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.sweep", OrphanSweepProperties.class);

    assertThat(unconfigured).isEqualTo(new OrphanSweepProperties(true, GRACE_PERIOD, 1000, 50_000));
  }

  @Test
  void aGracePeriodOrALimitOfNothingIsRefused() {
    assertThatThrownBy(() -> new OrphanSweepProperties(true, Duration.ZERO, 1000, 50_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.sweep.grace-period");
    assertThatThrownBy(() -> new OrphanSweepProperties(true, GRACE_PERIOD, 0, 50_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.sweep.deletions-per-run");
    assertThatThrownBy(() -> new OrphanSweepProperties(true, GRACE_PERIOD, 1000, 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.sweep.rows-checked-per-run");
  }

  @Test
  @DisplayName("a grace period no longer than the longest upload is refused: it would delete an upload's bytes")
  void aGracePeriodNoLongerThanTheLongestUploadIsRefused() {
    Duration longestUpload = Duration.ofMinutes(15);
    UploadProperties uploads = new UploadProperties(DataSize.ofMegabytes(100), Duration.ofSeconds(30), longestUpload);
    OrphanSweepProperties tooShort = new OrphanSweepProperties(true, longestUpload, 1000, 50_000);
    OrphanSweepProperties longEnough = new OrphanSweepProperties(true, longestUpload.plusSeconds(1), 1000, 50_000);

    assertThatThrownBy(() -> serviceWith(tooShort, uploads))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.sweep.grace-period")
        .hasMessageContaining("workspace.uploads.time-limit");
    assertThat(serviceWith(longEnough, uploads)).isNotNull();
  }

  private OrphanSweepSchedule scheduleWith(OrphanSweepProperties properties) {
    return new OrphanSweepSchedule(sweep, properties, clock);
  }

  private static OrphanSweepProperties sweepThatIs(boolean enabled) {
    return new OrphanSweepProperties(enabled, GRACE_PERIOD, 1000, 50_000);
  }

  private static OrphanSweepService serviceWith(OrphanSweepProperties properties, UploadProperties uploads) {
    return new OrphanSweepService(
        mock(ContentStore.class), mock(StorageKeyRepository.class), mock(JobLocks.class), properties, uploads);
  }
}

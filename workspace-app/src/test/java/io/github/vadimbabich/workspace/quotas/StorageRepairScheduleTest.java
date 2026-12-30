package io.github.vadimbabich.workspace.quotas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.config.StorageCounterRepair.CorrectedCounter;
import io.github.vadimbabich.workspace.support.LogCapture;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("The scheduled repair of the storage counters")
class StorageRepairScheduleTest {

  private static final long FAILING_COMPANY = 1;
  private static final long NEXT_COMPANY = 2;

  private final StorageRepairService repairs = mock(StorageRepairService.class);
  private final StorageRepairSchedule schedule = new StorageRepairSchedule(repairs);

  @Test
  @DisplayName("goes on with the next company after a failure, and names the company it left")
  void goesOnWithTheNextCompanyAfterAFailure() {
    CorrectedCounter corrected = new CorrectedCounter(Optional.empty(), 7, 100);

    when(repairs.companyIds()).thenReturn(Mono.just(List.of(FAILING_COMPANY, NEXT_COMPANY)));
    when(repairs.repair(FAILING_COMPANY)).thenReturn(Mono.error(new QueryTimeoutException("canceled")));
    when(repairs.repair(NEXT_COMPANY)).thenReturn(Mono.just(List.of(corrected)));

    try (LogCapture log = LogCapture.open(StorageRepairSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.repairCounters()).verifyComplete();

      assertThat(log.events()).satisfiesExactly(
          failure -> {
            assertThat(LogCapture.keyValueOf(failure, "companyId")).isEqualTo("1");
            assertThat(LogCapture.keyValueOf(failure, "error.type")).isEqualTo(QueryTimeoutException.class.getName());
            assertThat(LogCapture.keyValueOf(failure, "error.message")).contains("canceled");
          },
          correction -> assertThat(LogCapture.keyValueOf(correction, "companyId")).isEqualTo("2"));
    }
  }

  @Test
  @DisplayName("goes on with the next company when a repair's connection goes silent")
  void goesOnWhenTheConnectionOfARepairGoesSilent() {
    when(repairs.companyIds()).thenReturn(Mono.just(List.of(FAILING_COMPANY, NEXT_COMPANY)));
    when(repairs.repair(FAILING_COMPANY)).thenReturn(Mono.never());
    when(repairs.repair(NEXT_COMPANY)).thenReturn(Mono.just(List.of()));

    try (LogCapture log = LogCapture.open(StorageRepairSchedule.class.getName(), Level.WARN)) {
      StepVerifier.withVirtualTime(schedule::repairCounters)
          .thenAwait(Duration.ofMinutes(1))
          .expectComplete()
          .verify(Duration.ofSeconds(5));

      assertThat(log.events()).singleElement().satisfies(failure -> {
        assertThat(LogCapture.keyValueOf(failure, "companyId")).isEqualTo("1");
        assertThat(LogCapture.keyValueOf(failure, "error.type")).isEqualTo(TimeoutException.class.getName());
      });
    }

    verify(repairs).repair(NEXT_COMPANY);
  }

  @Test
  void aRunEndsWhenTheConnectionGoesSilentBeforeTheFirstCompany() {
    when(repairs.companyIds()).thenReturn(Mono.never());

    StepVerifier.withVirtualTime(schedule::repairCounters)
        .thenAwait(Duration.ofMinutes(1))
        .expectError(TimeoutException.class)
        .verify(Duration.ofSeconds(5));
  }

  @Test
  void aRepairThatCorrectsNothingWritesNoLine() {
    when(repairs.companyIds()).thenReturn(Mono.just(List.of(NEXT_COMPANY)));
    when(repairs.repair(NEXT_COMPANY)).thenReturn(Mono.just(List.of()));

    try (LogCapture log = LogCapture.open(StorageRepairSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.repairCounters()).verifyComplete();

      List<ILoggingEvent> lines = log.events();
      assertThat(lines).isEmpty();
    }
  }
}

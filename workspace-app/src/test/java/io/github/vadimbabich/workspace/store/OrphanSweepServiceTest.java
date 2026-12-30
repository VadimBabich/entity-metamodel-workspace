package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.config.JobLocks;
import io.github.vadimbabich.workspace.domain.ReferencedStorageKey;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("A sweep the store refuses one thing")
class OrphanSweepServiceTest {

  private static final Instant GRACE_ENDS_AT = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant OLD = GRACE_ENDS_AT.minusSeconds(1);
  private static final String FIRST_KEY = "7/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f";
  private static final String SECOND_KEY = "7/11111111-2222-3333-4444-555555555555";
  private static final String THIRD_KEY = "7/99999999-8888-7777-6666-555555555555";
  private static final String UNCHANGED_TAG = "\"tag\"";
  private static final DeletionRefusedException REFUSED_ABORT =
      new DeletionRefusedException(new IllegalStateException("403"));
  private static final ReadRefusedException REFUSED_READ = new ReadRefusedException(new IllegalStateException("403"));

  private final ContentStore store = mock(ContentStore.class);
  private final StorageKeyRepository storageKeys = mock(StorageKeyRepository.class);
  private final JobLocks jobLocks = mock(JobLocks.class);
  private static final UploadProperties UPLOADS =
      new UploadProperties(DataSize.ofMegabytes(100), Duration.ofSeconds(30), Duration.ofMinutes(15));

  private final OrphanSweepService sweep = new OrphanSweepService(
      store, storageKeys, jobLocks, new OrphanSweepProperties(true, Duration.ofDays(7), 1000, 50_000), UPLOADS);

  @BeforeEach
  void theStoreHoldsNothingUnnamed() {
    when(jobLocks.takenUnlessHeldElsewhere(anyInt(), anyInt())).thenReturn(Mono.just(true));
    when(jobLocks.idleTimeoutSwitchedOff()).thenReturn(Mono.empty());
    when(store.objects()).thenReturn(Flux.empty());
    when(store.unfinishedUploads()).thenReturn(Flux.empty());
    when(storageKeys.namedAfter(anyLong(), anyInt())).thenReturn(Mono.just(List.of()));
  }

  @Test
  @DisplayName("the transaction may stay idle before the store is asked for anything, however long it answers")
  void theTransactionMayStayIdleBeforeTheStoreIsAsked() {
    List<String> calls = new ArrayList<>();

    when(jobLocks.idleTimeoutSwitchedOff()).thenReturn(Mono.fromRunnable(() -> calls.add("timeout switched off")));
    when(store.objects()).thenAnswer(_ -> {
      calls.add("store asked");
      return Flux.empty();
    });

    StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(SweepReport.NOTHING)
        .verifyComplete();

    assertThat(calls).containsExactly("timeout switched off", "store asked");
  }

  @Test
  @DisplayName("an abort the store refuses is named and passed over, and the sweep goes on to the end")
  void anAbortTheStoreRefusesIsPassedOver() {
    UnfinishedUpload refused = new UnfinishedUpload(FIRST_KEY, "upload-1", OLD);
    UnfinishedUpload aborted = new UnfinishedUpload(SECOND_KEY, "upload-2", OLD);

    when(store.unfinishedUploads()).thenReturn(Flux.just(refused, aborted));
    when(store.abort(refused)).thenReturn(Mono.error(REFUSED_ABORT));
    when(store.abort(aborted)).thenReturn(Mono.empty());

    try (LogCapture log = LogCapture.open(OrphanSweepService.class.getName(), Level.WARN)) {
      StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
          .expectNext(new SweepReport(0, 0, 1, 0))
          .verifyComplete();

      assertThat(log.events())
          .singleElement()
          .satisfies(warning -> assertThat(LogCapture.keyValueOf(warning, "storageKey")).isEqualTo(FIRST_KEY));
    }
  }

  @Test
  @DisplayName("a run deletes no more than its limit, also when one listing holds more orphans")
  void aRunDeletesNoMoreThanItsLimit() {
    OrphanSweepService deletingOneARun = new OrphanSweepService(
        store, storageKeys, jobLocks, new OrphanSweepProperties(true, Duration.ofDays(7), 1, 50_000), UPLOADS);

    when(store.objects()).thenReturn(Flux.just(new StoredObject(FIRST_KEY, OLD), new StoredObject(SECOND_KEY, OLD)));
    when(storageKeys.namedByARowAmong(anyCollection())).thenReturn(Mono.just(List.of()));
    when(store.delete(anyString())).thenReturn(Mono.empty());

    StepVerifier.create(deletingOneARun.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(new SweepReport(1, 0, 0, 0))
        .verifyComplete();

    verify(store).delete(FIRST_KEY);
    verify(store, never()).delete(SECOND_KEY);
  }

  @Test
  @DisplayName("a row purged while the check ran, with its bytes, is not reported as missing them")
  void aRowPurgedDuringTheCheckIsNotReported() {
    ReferencedStorageKey purgedMeanwhile = new ReferencedStorageKey(1L, FIRST_KEY, "\"tag\"");

    when(storageKeys.namedAfter(0, 500)).thenReturn(Mono.just(List.of(purgedMeanwhile)));
    when(store.tagOf(FIRST_KEY)).thenReturn(Mono.just(Optional.empty()));
    when(storageKeys.namedByARowAmong(List.of(FIRST_KEY))).thenReturn(Mono.just(List.of()));

    try (LogCapture log = LogCapture.open(OrphanSweepService.class.getName(), Level.WARN)) {
      StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
          .expectNext(SweepReport.NOTHING)
          .verifyComplete();

      assertThat(log.events()).isEmpty();
    }
  }

  @Test
  @DisplayName("a row that still names bytes the store lacks is reported")
  void aRowThatStillNamesMissingBytesIsReported() {
    ReferencedStorageKey withoutBytes = new ReferencedStorageKey(1L, FIRST_KEY, "\"tag\"");

    when(storageKeys.namedAfter(0, 500)).thenReturn(Mono.just(List.of(withoutBytes)));
    when(store.tagOf(FIRST_KEY)).thenReturn(Mono.just(Optional.empty()));
    when(storageKeys.namedByARowAmong(List.of(FIRST_KEY))).thenReturn(Mono.just(List.of(FIRST_KEY)));

    StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(new SweepReport(0, 0, 0, 1))
        .verifyComplete();
  }

  @Test
  @DisplayName("a store that goes away while the rows are checked leaves the report of what was done before")
  void aStoreThatGoesAwayDuringTheCheckLeavesTheReport() {
    UnfinishedUpload aborted = new UnfinishedUpload(SECOND_KEY, "upload-2", OLD);
    ReferencedStorageKey unchecked = new ReferencedStorageKey(1L, FIRST_KEY, "\"tag\"");
    ProblemConditionException storeIsAway =
        new ProblemConditionException(ProblemCondition.CONTENT_STORE_UNAVAILABLE);

    when(store.unfinishedUploads()).thenReturn(Flux.just(aborted));
    when(store.abort(aborted)).thenReturn(Mono.empty());
    when(storageKeys.namedAfter(0, 500)).thenReturn(Mono.just(List.of(unchecked)));
    when(store.tagOf(FIRST_KEY)).thenReturn(Mono.error(storeIsAway));

    try (LogCapture log = LogCapture.open(OrphanSweepService.class.getName(), Level.WARN)) {
      StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
          .expectNext(new SweepReport(0, 0, 1, 0))
          .verifyComplete();

      assertThat(log.events()).hasSize(1);
    }
  }

  @Test
  @DisplayName("a row whose bytes the store will not describe is counted, and the rows behind it are checked")
  void aRowTheStoreWillNotDescribeIsCounted() {
    ReferencedStorageKey refused = new ReferencedStorageKey(1L, FIRST_KEY, "\"tag\"");
    ReferencedStorageKey changed = new ReferencedStorageKey(2L, SECOND_KEY, "\"tag\"");

    when(storageKeys.namedAfter(0, 500)).thenReturn(Mono.just(List.of(refused, changed)));
    when(store.tagOf(FIRST_KEY)).thenReturn(Mono.error(REFUSED_READ));
    when(store.tagOf(SECOND_KEY)).thenReturn(Mono.just(Optional.of("\"another tag\"")));

    StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(new SweepReport(0, 0, 0, 2))
        .verifyComplete();
  }

  @Test
  @DisplayName("a run checks no more rows than its limit; the next goes on behind them, then from the first row")
  void aRunChecksNoMoreRowsThanItsLimitAndTheNextGoesOn() {
    OrphanSweepService checkingTwoRowsARun = new OrphanSweepService(
        store, storageKeys, jobLocks, new OrphanSweepProperties(true, Duration.ofDays(7), 1000, 2), UPLOADS);
    ReferencedStorageKey first = new ReferencedStorageKey(1L, FIRST_KEY, UNCHANGED_TAG);
    ReferencedStorageKey second = new ReferencedStorageKey(2L, SECOND_KEY, UNCHANGED_TAG);
    ReferencedStorageKey third = new ReferencedStorageKey(3L, THIRD_KEY, UNCHANGED_TAG);

    when(storageKeys.namedAfter(0, 500)).thenReturn(Mono.just(List.of(first, second, third)));
    when(storageKeys.namedAfter(2, 500)).thenReturn(Mono.just(List.of(third)));
    when(store.tagOf(anyString())).thenReturn(Mono.just(Optional.of(UNCHANGED_TAG)));

    StepVerifier.create(checkingTwoRowsARun.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(SweepReport.NOTHING)
        .verifyComplete();

    verify(store, never()).tagOf(THIRD_KEY);

    StepVerifier.create(checkingTwoRowsARun.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(SweepReport.NOTHING)
        .verifyComplete();

    verify(store).tagOf(THIRD_KEY);
    verify(store, times(2)).tagOf(FIRST_KEY);
    verify(store).tagOf(SECOND_KEY);
  }

  @Test
  @DisplayName("a row the store went away at is the first the next run checks")
  void aRowTheStoreWentAwayAtIsCheckedFirstByTheNextRun() {
    ReferencedStorageKey checked = new ReferencedStorageKey(1L, FIRST_KEY, UNCHANGED_TAG);
    ReferencedStorageKey unchecked = new ReferencedStorageKey(2L, SECOND_KEY, UNCHANGED_TAG);
    ProblemConditionException storeIsAway =
        new ProblemConditionException(ProblemCondition.CONTENT_STORE_UNAVAILABLE);

    when(storageKeys.namedAfter(0, 500)).thenReturn(Mono.just(List.of(checked, unchecked)));
    when(storageKeys.namedAfter(1, 500)).thenReturn(Mono.just(List.of(unchecked)));
    when(store.tagOf(FIRST_KEY)).thenReturn(Mono.just(Optional.of(UNCHANGED_TAG)));
    when(store.tagOf(SECOND_KEY))
        .thenReturn(Mono.error(storeIsAway))
        .thenReturn(Mono.just(Optional.of("\"another tag\"")));

    StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(SweepReport.NOTHING)
        .verifyComplete();
    StepVerifier.create(sweep.sweepUnlessAnotherRuns(GRACE_ENDS_AT))
        .expectNext(new SweepReport(0, 0, 0, 1))
        .verifyComplete();

    verify(storageKeys).namedAfter(1, 500);
  }
}

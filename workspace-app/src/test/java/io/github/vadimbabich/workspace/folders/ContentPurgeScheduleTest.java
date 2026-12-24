package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.domain.UnusedBlob;
import io.github.vadimbabich.workspace.store.DeletionRefusedException;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("A run that deletes unused bytes")
class ContentPurgeScheduleTest {

  private static final UnusedBlob FIRST = new UnusedBlob(1L, 1L, "1/first");
  private static final UnusedBlob SECOND = new UnusedBlob(2L, 1L, "1/second");
  private static final UnusedBlob OF_ANOTHER_COMPANY = new UnusedBlob(3L, 2L, "2/third");

  private final BlobSweepService sweep = mock(BlobSweepService.class);
  private final ContentPurgeSchedule schedule = new ContentPurgeSchedule(sweep);

  @BeforeEach
  void twoCompaniesHaveUnusedBytes() {
    when(sweep.companiesWithUnusedBlobs()).thenReturn(Mono.just(List.of(1L, 2L)));
    when(sweep.unusedIn(1L)).thenReturn(Mono.just(List.of(FIRST, SECOND)));
    when(sweep.unusedIn(2L)).thenReturn(Mono.just(List.of(OF_ANOTHER_COMPANY)));
    when(sweep.remove(any())).thenReturn(Mono.just(true));
  }

  @Test
  @DisplayName("goes on after an object the store will not delete, and names it")
  void goesOnAfterAnObjectTheStoreWillNotDelete() {
    DeletionRefusedException refusal = new DeletionRefusedException(new IllegalStateException("object is locked"));

    when(sweep.remove(FIRST)).thenReturn(Mono.error(refusal));

    try (LogCapture log = LogCapture.open(ContentPurgeSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.deleteUnusedBytes()).verifyComplete();

      assertThat(log.events())
          .singleElement()
          .satisfies(warning -> assertThat(LogCapture.keyValueOf(warning, "storageKey")).isEqualTo("1/first"));
    }

    verify(sweep).remove(SECOND);
    verify(sweep).remove(OF_ANOTHER_COMPANY);
  }

  @Test
  void endsWhenTheStoreIsAway() {
    ProblemConditionException storeIsAway =
        new ProblemConditionException(ProblemCondition.CONTENT_STORE_UNAVAILABLE);

    when(sweep.remove(FIRST)).thenReturn(Mono.error(storeIsAway));

    StepVerifier.create(schedule.deleteUnusedBytes()).verifyComplete();

    verify(sweep, never()).remove(SECOND);
    verify(sweep, never()).remove(OF_ANOTHER_COMPANY);
  }
}

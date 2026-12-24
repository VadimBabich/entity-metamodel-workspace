package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Rendition;
import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.store.ContentStore;
import io.github.vadimbabich.workspace.store.ReadRefusedException;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.thumbnails.ImageRefusedException;
import io.github.vadimbabich.workspace.thumbnails.JdkThumbnails;
import io.github.vadimbabich.workspace.thumbnails.Thumbnail;
import io.github.vadimbabich.workspace.thumbnails.ThumbnailNotDrawnException;
import io.github.vadimbabich.workspace.thumbnails.ThumbnailProperties;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("A run that makes thumbnails")
class ThumbnailScheduleTest {

  private static final int LARGEST_SOURCE = 1000;
  private static final byte[] IMAGE = {1, 2, 3};
  private static final Thumbnail THUMBNAIL = new Thumbnail(new byte[] {4, 5}, 256, 128);
  private static final PendingThumbnail FIRST = pendingOf(1L, 1L, "1/first", LARGEST_SOURCE);
  private static final PendingThumbnail SECOND = pendingOf(2L, 1L, "1/second", 10);

  private final ThumbnailService thumbnails = mock(ThumbnailService.class);
  private final ContentStore store = mock(ContentStore.class);
  private final JdkThumbnails drawer = mock(JdkThumbnails.class);
  private final ThumbnailProperties properties =
      new ThumbnailProperties(256, 1_000_000, 1_000_000, DataSize.ofBytes(LARGEST_SOURCE), 3, 20);
  private final ThumbnailSchedule schedule = new ThumbnailSchedule(thumbnails, store, drawer, properties);

  @BeforeEach
  void aCompanyHasTwoThumbnailsToMake() {
    when(thumbnails.companiesWithPendingThumbnails()).thenReturn(Mono.just(List.of(1L)));
    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(FIRST, SECOND)));
    when(thumbnails.record(any(), any())).thenReturn(Mono.empty());
    when(thumbnails.giveUp(any())).thenReturn(Mono.empty());
    when(thumbnails.countAttempt(any())).thenReturn(Mono.empty());
    when(thumbnails.moveToTheBack(any())).thenReturn(Mono.empty());
    when(thumbnails.giveBackTheAttempt(any())).thenReturn(Mono.empty());
    when(store.bytesOf(anyString(), anyInt())).thenReturn(Mono.just(IMAGE));
    when(store.write(anyString(), any(), any())).thenReturn(Mono.just("\"etag\""));
    when(store.discard(anyString())).thenReturn(Mono.empty());
    when(drawer.of(IMAGE)).thenReturn(Mono.just(THUMBNAIL));
  }

  @Test
  @DisplayName("an attempt is counted once the image is read and before it is drawn: a drawing that kills the "
      + "process is then not begun for ever")
  void anAttemptIsCountedBeforeTheDrawing() {
    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(FIRST)));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    InOrder steps = inOrder(store, thumbnails, drawer);
    steps.verify(store).bytesOf("1/first", LARGEST_SOURCE);
    steps.verify(thumbnails).countAttempt(FIRST);
    steps.verify(drawer).of(IMAGE);
  }

  @Test
  @DisplayName("an image whose drawing was begun as often as allowed is given up unread, and the next is made")
  void anImageBegunAsOftenAsAllowedIsGivenUp() {
    PendingThumbnail begunThreeTimes = pendingOf(3L, 1L, "1/begun", 10, 3);

    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(begunThreeTimes, SECOND)));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails).giveUp(begunThreeTimes);
    verify(store, never()).bytesOf(eq("1/begun"), anyInt());
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("a thumbnail the store does not take costs its image no attempt: the image waits behind the others")
  void aThumbnailTheStoreDoesNotTakeCostsNoAttempt() {
    when(store.write(anyString(), any(), any()))
        .thenReturn(Mono.error(storeIsAway()))
        .thenReturn(Mono.just("\"etag\""));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    InOrder steps = inOrder(thumbnails);
    steps.verify(thumbnails).countAttempt(FIRST);
    steps.verify(thumbnails).giveBackTheAttempt(FIRST);
    steps.verify(thumbnails).moveToTheBack(FIRST);
    verify(thumbnails, never()).giveBackTheAttempt(SECOND);
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("an image over the source limit is given up without being read; one at the limit is read")
  void anImageOverTheSourceLimitIsNotRead() {
    PendingThumbnail tooLarge = pendingOf(3L, 1L, "1/too-large", LARGEST_SOURCE + 1);

    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(tooLarge, FIRST)));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails).giveUp(tooLarge);
    verify(store, never()).bytesOf(eq("1/too-large"), anyInt());
    verify(store).bytesOf("1/first", LARGEST_SOURCE);
    verify(thumbnails).record(eq(FIRST), any());
  }

  @Test
  @DisplayName("a version of no bytes is given up without being read, and the run goes on")
  void aVersionOfNoBytesIsNotRead() {
    PendingThumbnail empty = pendingOf(3L, 1L, "1/empty", 0);

    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(empty, SECOND)));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails).giveUp(empty);
    verify(store, never()).bytesOf(eq("1/empty"), anyInt());
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("an image the drawer refuses is given up, and the line says why")
  void anImageTheDrawerRefusesIsGivenUp() {
    when(drawer.of(IMAGE)).thenReturn(Mono.error(new ImageRefusedException(ImageRefusedException.Reason.UNREADABLE, null)));
    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(FIRST)));

    try (LogCapture log = LogCapture.open(ThumbnailSchedule.class.getName(), Level.INFO)) {
      StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

      assertThat(log.events())
          .singleElement()
          .satisfies(line -> assertThat(LogCapture.keyValueOf(line, "event.reason")).isEqualTo("unreadable"));
    }

    verify(thumbnails).giveUp(FIRST);
  }

  @Test
  @DisplayName("an image the store refuses to hand out is passed over and costs it no attempt: the store's keys "
      + "may have expired for every image")
  void anImageTheStoreRefusesIsPassedOverUncounted() {
    ReadRefusedException refusal = new ReadRefusedException(new IllegalStateException("403"));

    when(store.bytesOf("1/first", LARGEST_SOURCE)).thenReturn(Mono.error(refusal));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails, never()).countAttempt(FIRST);
    verify(thumbnails, never()).giveUp(any());
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("a store that refuses two images in a row ends the company's turn")
  void aStoreThatRefusesTwiceInARowEndsTheTurn() {
    PendingThumbnail third = pendingOf(3L, 1L, "1/third", 10);
    ReadRefusedException refusal = new ReadRefusedException(new IllegalStateException("403"));

    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(FIRST, SECOND, third)));
    when(store.bytesOf("1/first", LARGEST_SOURCE)).thenReturn(Mono.error(refusal));
    when(store.bytesOf("1/second", 10)).thenReturn(Mono.error(refusal));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails, never()).countAttempt(any());
    verify(store, never()).bytesOf(eq("1/third"), anyInt());
  }

  @Test
  @DisplayName("a thumbnail whose making never ends is given up for this run after two minutes, and waits behind "
      + "the others")
  void aMakingThatNeverEndsIsGivenUpForThisRun() {
    when(store.bytesOf("1/first", LARGEST_SOURCE)).thenReturn(Mono.never());

    StepVerifier.withVirtualTime(() -> schedule.makeThumbnails())
        .thenAwait(Duration.ofMinutes(2))
        .expectComplete()
        .verify(Duration.ofSeconds(5));

    verify(thumbnails).moveToTheBack(FIRST);
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("a drawing that failed for want of memory was counted when it began, not again, and the run goes on")
  void aDrawingThatFailedForWantOfMemoryCountsAsAnAttempt() {
    ThumbnailNotDrawnException noMemory = new ThumbnailNotDrawnException(new OutOfMemoryError("Java heap space"));

    when(drawer.of(IMAGE)).thenReturn(Mono.error(noMemory)).thenReturn(Mono.just(THUMBNAIL));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails, times(1)).countAttempt(FIRST);
    verify(thumbnails, never()).giveUp(any());
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("a store that fails for two images in a row ends the company's turn, counts against no image, and "
      + "the next company is still served")
  void aStoreThatFailsTwiceInARowEndsTheTurn() {
    PendingThumbnail third = pendingOf(3L, 1L, "1/third", 10);

    when(thumbnails.companiesWithPendingThumbnails()).thenReturn(Mono.just(List.of(1L, 2L)));
    when(thumbnails.pendingIn(2L)).thenReturn(Mono.just(List.of()));
    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(FIRST, SECOND, third)));
    when(store.bytesOf("1/first", LARGEST_SOURCE)).thenReturn(Mono.error(storeIsAway()));
    when(store.bytesOf("1/second", 10)).thenReturn(Mono.error(storeIsAway()));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails, never()).countAttempt(any());
    verify(thumbnails, never()).giveUp(any());
    verify(store, never()).bytesOf(eq("1/third"), anyInt());
    verify(thumbnails).pendingIn(2L);
  }

  @Test
  @DisplayName("one image the store fails for is named and passed over, and the images behind it are made")
  void oneImageTheStoreFailsForIsPassedOver() {
    PendingThumbnail third = pendingOf(3L, 1L, "1/third", 10);

    when(thumbnails.pendingIn(1L)).thenReturn(Mono.just(List.of(FIRST, SECOND, third)));
    when(store.bytesOf("1/first", LARGEST_SOURCE)).thenReturn(Mono.error(storeIsAway()));
    when(store.bytesOf("1/third", 10)).thenReturn(Mono.error(storeIsAway()));

    try (LogCapture log = LogCapture.open(ThumbnailSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

      assertThat(log.events())
          .extracting(warning -> LogCapture.keyValueOf(warning, "versionId"))
          .containsExactly("1", "3");
    }

    verify(thumbnails, never()).countAttempt(FIRST);
    verify(thumbnails, never()).countAttempt(third);
    verify(thumbnails).moveToTheBack(FIRST);
    verify(thumbnails).moveToTheBack(third);
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("an image that fails in a way nobody foresaw is named and waits behind the others, and the next is "
      + "made")
  void anImageThatFailsUnforeseenIsPassedOver() {
    when(store.bytesOf("1/first", LARGEST_SOURCE)).thenReturn(Mono.error(new IllegalStateException("unforeseen")));

    try (LogCapture log = LogCapture.open(ThumbnailSchedule.class.getName(), Level.ERROR)) {
      StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

      assertThat(log.events())
          .singleElement()
          .satisfies(error -> assertThat(LogCapture.keyValueOf(error, "versionId")).isEqualTo("1"));
    }

    verify(thumbnails).moveToTheBack(FIRST);
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("while a drawing of an earlier run still goes on, a run reads no image and counts no attempt")
  void whileAnEarlierDrawingGoesOnARunReadsNoImage() {
    when(drawer.isDrawing()).thenReturn(true);

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(thumbnails, never()).companiesWithPendingThumbnails();
    verify(store, never()).bytesOf(anyString(), anyInt());
  }

  @Test
  @DisplayName("after a drawing that overran its two minutes and still goes on, the next image is not begun")
  void afterADrawingThatOverranTheNextImageIsNotBegun() {
    when(drawer.of(IMAGE)).thenReturn(Mono.never());
    when(drawer.isDrawing()).thenReturn(false, false, true);

    StepVerifier.withVirtualTime(() -> schedule.makeThumbnails())
        .thenAwait(Duration.ofMinutes(2))
        .expectComplete()
        .verify(Duration.ofSeconds(5));

    verify(thumbnails).moveToTheBack(FIRST);
    verify(store, never()).bytesOf(eq("1/second"), anyInt());
    verify(thumbnails, never()).countAttempt(SECOND);
  }

  private static ProblemConditionException storeIsAway() {
    return new ProblemConditionException(ProblemCondition.CONTENT_STORE_UNAVAILABLE);
  }

  @Test
  @DisplayName("a thumbnail the database does not take is named, counted once, and the run goes on")
  void aThumbnailTheDatabaseDoesNotTakeCountsAsAnAttempt() {
    when(thumbnails.record(eq(FIRST), any()))
        .thenReturn(Mono.error(new TransientDataAccessResourceException("connection lost")));

    try (LogCapture log = LogCapture.open(ThumbnailSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

      assertThat(log.events())
          .singleElement()
          .satisfies(warning -> assertThat(LogCapture.keyValueOf(warning, "versionId")).isEqualTo("1"));
    }

    verify(thumbnails, times(1)).countAttempt(FIRST);
    verify(store, never()).discard(anyString());
    verify(thumbnails).record(eq(SECOND), any());
  }

  @Test
  @DisplayName("a thumbnail whose rendition went meanwhile is deleted from the store again")
  void aThumbnailNoLongerWantedIsDeletedAgain() {
    when(thumbnails.record(eq(FIRST), any())).thenReturn(Mono.error(new RenditionNotPendingException()));

    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();

    verify(store).discard(anyString());
    verify(thumbnails).record(eq(SECOND), any());
  }

  private static PendingThumbnail pendingOf(long versionId, long companyId, String storageKey, long sizeBytes) {
    return pendingOf(versionId, companyId, storageKey, sizeBytes, 0);
  }

  private static PendingThumbnail pendingOf(
      long versionId, long companyId, String storageKey, long sizeBytes, int attempts) {
    Rendition rendition = new Rendition(
        versionId, companyId, versionId, Rendition.THUMBNAIL, Rendition.PENDING, attempts, null, null, null,
        Instant.EPOCH);
    Version version = new Version(versionId, companyId, 7L, 1, 9L, sizeBytes, "image/png", null, "seed", null);
    Blob source = new Blob(9L, companyId, storageKey, null, null, null);

    return new PendingThumbnail(rendition, version, source);
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.store.ContentStore;
import io.github.vadimbabich.workspace.store.ReadRefusedException;
import io.github.vadimbabich.workspace.store.Sha256;
import io.github.vadimbabich.workspace.store.StorageKeys;
import io.github.vadimbabich.workspace.thumbnails.ImageRefusedException;
import io.github.vadimbabich.workspace.thumbnails.JdkThumbnails;
import io.github.vadimbabich.workspace.thumbnails.Thumbnail;
import io.github.vadimbabich.workspace.thumbnails.ThumbnailNotDrawnException;
import io.github.vadimbabich.workspace.thumbnails.ThumbnailProperties;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

// One image at a time, which bounds the heap. Every instance runs the job; when two draw the same thumbnail, the
// second to record deletes its bytes.
@Component
class ThumbnailSchedule {

  static final String JOB_NAME = "system:thumbnails";

  private static final int STORE_FAILURES_THAT_END_A_TURN = 2;
  private static final Duration LONGEST_MAKING = Duration.ofMinutes(2);
  private static final String INTERVAL = "${workspace.thumbnails.interval:10s}";
  private static final Logger LOG = LoggerFactory.getLogger(ThumbnailSchedule.class);

  private final ThumbnailService thumbnails;
  private final ContentStore store;
  private final JdkThumbnails drawer;
  private final ThumbnailProperties properties;

  ThumbnailSchedule(
      ThumbnailService thumbnails, ContentStore store, JdkThumbnails drawer, ThumbnailProperties properties) {
    this.thumbnails = thumbnails;
    this.store = store;
    this.drawer = drawer;
    this.properties = properties;
  }

  // One failure is passed over, so a damaged object cannot hold up the others. Two in a row end the company's turn: the
  // store is likely away.
  @Scheduled(initialDelayString = INTERVAL, fixedDelayString = INTERVAL)
  Mono<Void> makeThumbnails() {
    return Mono.defer(this::madeUnlessADrawingStillGoesOn);
  }

  // A decode cannot be stopped. Beginning another beside it would add up their memory.
  private Mono<Void> madeUnlessADrawingStillGoesOn() {
    if (drawer.isDrawing()) {
      LOG.atWarn()
          .log("A drawing that overran its time still goes on; no thumbnail is made until it ends");

      return Mono.empty();
    }

    return thumbnails.companiesWithPendingThumbnails()
        .flatMapIterable(companyIds -> companyIds)
        .concatMap(this::makeThumbnailsOf)
        .then();
  }

  private Mono<Void> makeThumbnailsOf(long companyId) {
    ActingParty job = new ActingParty(companyId, JOB_NAME);

    return thumbnails.pendingIn(companyId)
        .flatMapIterable(pendingThumbnails -> pendingThumbnails)
        .concatMap(this::madeOrLeft)
        .scan(0, ThumbnailSchedule::storeFailuresInARow)
        .takeUntil(ThumbnailSchedule::endsTheTurn)
        .doOnNext(failuresInARow -> logAnEndedTurn(companyId, failuresInARow))
        .then()
        .contextWrite(job::actingIn);
  }

  private Mono<StoreAnswer> madeOrLeft(PendingThumbnail pending) {
    return made(pending)
        .timeout(LONGEST_MAKING)
        .thenReturn(StoreAnswer.GIVEN)
        .onErrorResume(TimeoutException.class, overrun -> givenUpForThisRun(pending, overrun))
        .onErrorResume(ProblemConditionException.class, failure -> passedOver(pending, failure))
        .onErrorResume(ReadRefusedException.class, refusal -> passedOver(pending, refusal))
        .onErrorResume(Exception.class, failure -> failedUnforeseen(pending, failure));
  }

  private Mono<Void> made(PendingThumbnail pending) {
    if (drawer.isDrawing()) {
      return Mono.empty();
    }

    long sourceSize = pending.version().sizeBytes();

    if (sourceSize > properties.maxSourceSize().toBytes()) {
      return givenUp(pending, "source-too-large");
    }

    // An upload is never empty; a version written by SQL may be.
    if (sourceSize < 1) {
      return givenUp(pending, "unreadable");
    }

    if (pending.rendition().attempts() >= properties.attempts()) {
      return givenUp(pending, "attempts-used-up");
    }

    return store.bytesOf(pending.source().storageKey(), Math.toIntExact(sourceSize))
        .delayUntil(_ -> thumbnails.countAttempt(pending))
        .flatMap(drawer::of)
        .flatMap(thumbnail -> storedAndRecorded(pending, thumbnail))
        .onErrorResume(ImageRefusedException.class, refusal -> givenUp(pending, reasonOf(refusal)))
        .onErrorResume(ThumbnailSchedule::isMissingContent, _ -> givenUp(pending, "content-missing"))
        .onErrorResume(ThumbnailNotDrawnException.class, failure -> notMadeThisTime(pending, failure));
  }

  private Mono<StoreAnswer> givenUpForThisRun(PendingThumbnail pending, TimeoutException overrun) {
    return notMadeThisTime(pending, overrun)
        .then(thumbnails.moveToTheBack(pending))
        .thenReturn(StoreAnswer.GIVEN);
  }

  private Mono<Void> storedAndRecorded(PendingThumbnail pending, Thumbnail thumbnail) {
    String storageKey = StorageKeys.newKeyOf(pending.rendition().companyId());
    byte[] png = thumbnail.png();

    return store.write(storageKey, OptionalLong.of(png.length), Flux.just(ByteBuffer.wrap(png)))
        .onErrorResume(ProblemConditionException.class, failure -> notTakenByTheStore(pending, failure))
        .map(storedEtag ->
            new StoredThumbnail(storageKey, storedEtag, Sha256.hexOf(png), thumbnail.width(), thumbnail.height()))
        .flatMap(stored -> recorded(pending, stored));
  }

  private Mono<String> notTakenByTheStore(PendingThumbnail pending, ProblemConditionException failure) {
    return thumbnails.giveBackTheAttempt(pending)
        .then(Mono.error(failure));
  }

  // The bytes stay after a database failure: a lost connection may hide a commit.
  private Mono<Void> recorded(PendingThumbnail pending, StoredThumbnail stored) {
    return thumbnails.record(pending, stored)
        .onErrorResume(RenditionNotPendingException.class, _ -> store.discard(stored.storageKey()))
        .onErrorResume(DataAccessException.class, failure -> leftForALaterRun(pending, failure));
  }

  private Mono<Void> givenUp(PendingThumbnail pending, String reason) {
    LOG.atInfo()
        .addKeyValue("companyId", pending.rendition().companyId())
        .addKeyValue("versionId", pending.rendition().versionId())
        .addKeyValue("event.reason", reason)
        .log("An image gets no thumbnail");

    return thumbnails.giveUp(pending);
  }

  private static Mono<Void> leftForALaterRun(PendingThumbnail pending, DataAccessException failure) {
    LOG.atWarn()
        .addKeyValue("companyId", pending.rendition().companyId())
        .addKeyValue("versionId", pending.rendition().versionId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("A thumbnail was stored but its record failed; a later run makes it again");

    return Mono.empty();
  }

  private static Mono<Void> notMadeThisTime(PendingThumbnail pending, Exception failure) {
    LOG.atWarn()
        .addKeyValue("companyId", pending.rendition().companyId())
        .addKeyValue("versionId", pending.rendition().versionId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("A thumbnail could not be made; a later run tries again");

    return Mono.empty();
  }

  private static boolean isMissingContent(Throwable failure) {
    return failure instanceof ProblemConditionException refusal && refusal.is(ProblemCondition.CONTENT_MISSING);
  }

  private static String reasonOf(ImageRefusedException refusal) {
    return refusal.reason().name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  private Mono<StoreAnswer> passedOver(PendingThumbnail pending, RuntimeException failure) {
    LOG.atWarn()
        .addKeyValue("companyId", pending.rendition().companyId())
        .addKeyValue("versionId", pending.rendition().versionId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", () -> String.valueOf(failure.getCause()))
        .log("The content store did not serve the making of a thumbnail; the image waits behind the others");

    return thumbnails.moveToTheBack(pending)
        .thenReturn(StoreAnswer.MISSED);
  }

  // Otherwise one image would end the run for every company, and come first again in the next.
  private Mono<StoreAnswer> failedUnforeseen(PendingThumbnail pending, Exception failure) {
    LOG.atError()
        .addKeyValue("companyId", pending.rendition().companyId())
        .addKeyValue("versionId", pending.rendition().versionId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("The making of a thumbnail failed in a way not foreseen; the image waits behind the others");

    return thumbnails.moveToTheBack(pending)
        .thenReturn(StoreAnswer.MISSED);
  }

  private static int storeFailuresInARow(int failuresSoFar, StoreAnswer answer) {
    if (answer == StoreAnswer.MISSED) {
      return failuresSoFar + 1;
    }

    return 0;
  }

  private static boolean endsTheTurn(int storeFailuresInARow) {
    return storeFailuresInARow >= STORE_FAILURES_THAT_END_A_TURN;
  }

  private static void logAnEndedTurn(long companyId, int storeFailuresInARow) {
    if (!endsTheTurn(storeFailuresInARow)) {
      return;
    }

    LOG.atWarn()
        .addKeyValue("companyId", companyId)
        .log("Images in a row could not be made; the company's other images wait for the next run");
  }

  private enum StoreAnswer { GIVEN, MISSED }
}

package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.config.JobLocks;
import io.github.vadimbabich.workspace.domain.ReferencedStorageKey;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

// Deletes objects no row names, left by a failed record or a crash, then reports rows whose bytes are missing or
// changed. Rows name only keys just written, so an unnamed object past the grace period stays unnamed.
@Service
class OrphanSweepService {

  static final int JOB_LOCKS = 1;
  static final int ORPHAN_SWEEP = 1;

  private static final int OBJECTS_JUDGED_TOGETHER = 500;
  private static final int ROWS_CHECKED_TOGETHER = 500;
  private static final Logger LOG = LoggerFactory.getLogger(OrphanSweepService.class);

  private final ContentStore store;
  private final StorageKeyRepository storageKeys;
  private final JobLocks jobLocks;
  private final OrphanSweepProperties properties;

  // Lets the runs together reach every row. In memory only: a restart begins at the first row.
  private final AtomicLong lastCheckedBlobId = new AtomicLong();

  OrphanSweepService(
      ContentStore store, StorageKeyRepository storageKeys, JobLocks jobLocks, OrphanSweepProperties properties,
      UploadProperties uploads) {
    // An upload's bytes are stored before its row is written; a shorter grace period would delete them.
    if (properties.gracePeriod().compareTo(uploads.timeLimit()) <= 0) {
      throw new IllegalStateException(OrphanSweepProperties.PREFIX + ".grace-period must be longer than "
          + UploadProperties.PREFIX + ".time-limit, but is " + properties.gracePeriod());
    }

    this.store = store;
    this.storageKeys = storageKeys;
    this.jobLocks = jobLocks;
    this.properties = properties;
  }

  // Empty when another sweep runs. The transaction holds the lock throughout: two sweeps at once would each judge what
  // the other deletes. Between its statements it waits for the store longer than a connection may stay idle.
  @Transactional
  Mono<SweepReport> sweepUnlessAnotherRuns(Instant graceEndsAt) {
    return jobLocks.takenUnlessHeldElsewhere(JOB_LOCKS, ORPHAN_SWEEP)
        .filter(Boolean::booleanValue)
        .delayUntil(_ -> jobLocks.idleTimeoutSwitchedOff())
        .flatMap(_ -> swept(graceEndsAt));
  }

  private Mono<SweepReport> swept(Instant graceEndsAt) {
    Mono<SweepReport> orphansDeleted = store.objects()
        .buffer(OBJECTS_JUDGED_TOGETHER)
        .concatMap(listedObjects -> sweptPage(SweptPage.of(listedObjects, graceEndsAt)))
        .scan(SweepReport.NOTHING, SweepReport::plus)
        .takeUntil(soFar -> soFar.deletedObjects() >= properties.deletionsPerRun())
        .last();

    return orphansDeleted
        .zipWhen(_ -> uploadsAborted(graceEndsAt), SweepReport::plus)
        .zipWhen(_ -> rowsWithoutTheirBytes(), SweepReport::plus);
  }

  private Flux<SweepReport> sweptPage(SweptPage page) {
    SweepReport foreignObjectsLeft = new SweepReport(0, page.foreignKeys().size(), 0, 0);

    if (!page.foreignKeys().isEmpty()) {
      logForeignObjects(page.foreignKeys());
    }

    if (page.oldOwnKeys().isEmpty()) {
      return Flux.just(foreignObjectsLeft);
    }

    return storageKeys.namedByARowAmong(page.oldOwnKeys())
        .map(page::keysNotAmong)
        .flatMapMany(Flux::fromIterable)
        .concatMap(this::deletedOrLeft)
        .startWith(foreignObjectsLeft);
  }

  private Mono<SweepReport> deletedOrLeft(String orphanKey) {
    return store.delete(orphanKey)
        .then(Mono.fromSupplier(() -> deletedOrphan(orphanKey)))
        .onErrorResume(DeletionRefusedException.class, refusal -> leftForTheNextRun(orphanKey, refusal));
  }

  private Mono<SweepReport> uploadsAborted(Instant graceEndsAt) {
    return store.unfinishedUploads()
        .filter(upload -> isAnOldUploadOfTheApplication(upload, graceEndsAt))
        .concatMap(this::aborted)
        .reduce(SweepReport.NOTHING, SweepReport::plus);
  }

  private static boolean isAnOldUploadOfTheApplication(UnfinishedUpload upload, Instant graceEndsAt) {
    if (StorageKeys.companyOf(upload.storageKey()).isEmpty()) {
      return false;
    }

    return upload.initiatedAt().isBefore(graceEndsAt);
  }

  private Mono<SweepReport> aborted(UnfinishedUpload upload) {
    return store.abort(upload)
        .then(Mono.fromSupplier(() -> abortedUpload(upload)))
        .onErrorResume(DeletionRefusedException.class, refusal -> leftForTheNextRun(upload.storageKey(), refusal));
  }

  // Reports only: a row is never removed for what the store says.
  private Mono<SweepReport> rowsWithoutTheirBytes() {
    return rowsOfThisRun()
        .concatMap(this::checkedAgainstTheStore)
        .scan(SweepReport.NOTHING, SweepReport::plus)
        .onErrorResume(ProblemConditionException.class, OrphanSweepService::checkCutShort)
        .last();
  }

  private static Flux<SweepReport> checkCutShort(ProblemConditionException failure) {
    LOG.atWarn()
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", () -> String.valueOf(failure.getCause()))
        .log("The content store ended the check of rows; the next run goes on where this one ended");

    return Flux.empty();
  }

  // From behind the last row checked, then from the first, so a table larger than the limit takes several runs.
  private Flux<ReferencedStorageKey> rowsOfThisRun() {
    long checkedLast = lastCheckedBlobId.get();
    Flux<ReferencedStorageKey> rowsBehind = rowsAfter(checkedLast);
    Flux<ReferencedStorageKey> rowsFromTheFirst = rowsAfter(0)
        .takeWhile(namedKey -> namedKey.blobId() <= checkedLast);

    return Flux.concat(rowsBehind, rowsFromTheFirst)
        .take(properties.rowsCheckedPerRun());
  }

  private Flux<ReferencedStorageKey> rowsAfter(long blobId) {
    return storageKeys.namedAfter(blobId, ROWS_CHECKED_TOGETHER)
        .expand(this::pageAfter)
        .concatMap(Flux::fromIterable);
  }

  private Mono<List<ReferencedStorageKey>> pageAfter(List<ReferencedStorageKey> readRows) {
    if (readRows.size() < ROWS_CHECKED_TOGETHER) {
      return Mono.empty();
    }

    return storageKeys.namedAfter(readRows.getLast().blobId(), ROWS_CHECKED_TOGETHER);
  }

  // Not advanced when the store is away, so the next run begins with this row.
  private Mono<SweepReport> checkedAgainstTheStore(ReferencedStorageKey namedKey) {
    return store.tagOf(namedKey.storageKey())
        .flatMap(tagInTheStore -> reportOn(namedKey, tagInTheStore))
        .onErrorResume(ReadRefusedException.class, _ -> Mono.just(rowWithoutItsBytes(namedKey, "content-refused")))
        .doOnNext(_ -> lastCheckedBlobId.set(namedKey.blobId()));
  }

  private Mono<SweepReport> reportOn(ReferencedStorageKey namedKey, Optional<String> tagInTheStore) {
    if (tagInTheStore.isEmpty()) {
      return missingUnlessPurgedMeanwhile(namedKey);
    }

    String tagWhenStored = namedKey.storedEtag();

    if (tagWhenStored != null && !tagWhenStored.equals(tagInTheStore.get())) {
      return Mono.just(rowWithoutItsBytes(namedKey, "content-changed"));
    }

    return Mono.just(SweepReport.NOTHING);
  }

  private Mono<SweepReport> missingUnlessPurgedMeanwhile(ReferencedStorageKey namedKey) {
    return storageKeys.namedByARowAmong(List.of(namedKey.storageKey()))
        .map(keysStillNamed -> missingIfStillNamed(namedKey, keysStillNamed));
  }

  private static SweepReport missingIfStillNamed(ReferencedStorageKey namedKey, List<String> keysStillNamed) {
    if (keysStillNamed.isEmpty()) {
      return SweepReport.NOTHING;
    }

    return rowWithoutItsBytes(namedKey, "content-missing");
  }

  private static SweepReport rowWithoutItsBytes(ReferencedStorageKey namedKey, String reason) {
    LOG.atWarn()
        .addKeyValue("storageKey", namedKey.storageKey())
        .addKeyValue("event.reason", reason)
        .log("A row names bytes the store does not hold as they were stored");

    return new SweepReport(0, 0, 0, 1);
  }

  private static SweepReport deletedOrphan(String orphanKey) {
    LOG.atInfo()
        .addKeyValue("storageKey", orphanKey)
        .log("An object no row names was deleted");

    return new SweepReport(1, 0, 0, 0);
  }

  private static SweepReport abortedUpload(UnfinishedUpload upload) {
    LOG.atInfo()
        .addKeyValue("storageKey", upload.storageKey())
        .log("An upload in parts that was never finished was aborted");

    return new SweepReport(0, 0, 1, 0);
  }

  private static void logForeignObjects(List<String> foreignKeys) {
    LOG.atWarn()
        .addKeyValue("storageKey", foreignKeys.getFirst())
        .addKeyValue("foreignObjects", foreignKeys.size())
        .log("The store holds objects the application did not make; they are left, the first is named");
  }

  private static Mono<SweepReport> leftForTheNextRun(String storageKey, DeletionRefusedException refusal) {
    LOG.atWarn()
        .addKeyValue("storageKey", storageKey)
        .addKeyValue("error.type", () -> refusal.getClass().getName())
        .addKeyValue("error.message", refusal::toString)
        .log("The store refused to remove what no row names; it stays until the next run");

    return Mono.just(SweepReport.NOTHING);
  }
}

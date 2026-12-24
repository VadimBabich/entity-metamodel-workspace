package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.UnusedBlob;
import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.store.DeletionRefusedException;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Every instance runs the job: a removal locks the blob's row, so a second instance finds it gone and does nothing.
@Component
class ContentPurgeSchedule {

  static final String JOB_NAME = "system:content-purge";

  private static final String INTERVAL = "${" + TrashProperties.PREFIX + ".content-interval:1m}";
  private static final Logger LOG = LoggerFactory.getLogger(ContentPurgeSchedule.class);

  private final BlobSweepService sweep;

  ContentPurgeSchedule(BlobSweepService sweep) {
    this.sweep = sweep;
  }

  // A store that does not answer ends the run: the next blob would only wait for it again.
  @Scheduled(initialDelayString = INTERVAL, fixedDelayString = INTERVAL)
  Mono<Void> deleteUnusedBytes() {
    return sweep.companiesWithUnusedBlobs()
        .flatMapIterable(companyIds -> companyIds)
        .concatMap(this::deleteUnusedBytesOf)
        .then()
        .onErrorResume(ProblemConditionException.class, ContentPurgeSchedule::endedByTheStore);
  }

  private Mono<Void> deleteUnusedBytesOf(long companyId) {
    ActingParty job = new ActingParty(companyId, JOB_NAME);

    return sweep.unusedIn(companyId)
        .flatMapIterable(unusedBlobs -> unusedBlobs)
        .concatMap(this::removedOrLeft)
        .then()
        .contextWrite(job::actingIn);
  }

  private Mono<Boolean> removedOrLeft(UnusedBlob unusedBlob) {
    return sweep.remove(unusedBlob)
        .onErrorResume(DataIntegrityViolationException.class, _ -> inUseAgain())
        .onErrorResume(DataAccessException.class, failure -> leftForTheNextRun(unusedBlob, failure))
        .onErrorResume(DeletionRefusedException.class, refusal -> leftForTheNextRun(unusedBlob, refusal));
  }

  // A copy took the bytes in use after they were listed.
  private static Mono<Boolean> inUseAgain() {
    return Mono.just(false);
  }

  private static Mono<Boolean> leftForTheNextRun(UnusedBlob unusedBlob, RuntimeException failure) {
    LOG.atWarn()
        .addKeyValue("companyId", unusedBlob.companyId())
        .addKeyValue("storageKey", unusedBlob.storageKey())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("Unused bytes could not be deleted; they stay until the next run");

    return Mono.just(false);
  }

  private static Mono<Void> endedByTheStore(ProblemConditionException failure) {
    LOG.atWarn()
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", () -> String.valueOf(failure.getCause()))
        .log("The content store did not delete unused bytes; they stay until the next run");

    return Mono.empty();
  }
}

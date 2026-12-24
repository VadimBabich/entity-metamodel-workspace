package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Rendition;
import io.github.vadimbabich.workspace.thumbnails.ThumbnailProperties;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// Steps for one company must run as a party of it: row security hides its renditions from any other.
@Service
class ThumbnailService {

  private final RenditionRepository renditions;
  private final BlobRepository blobs;
  private final ThumbnailProperties properties;
  private final Clock clock;

  ThumbnailService(
      RenditionRepository renditions, BlobRepository blobs, ThumbnailProperties properties, Clock clock) {
    this.renditions = renditions;
    this.blobs = blobs;
    this.properties = properties;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  Mono<List<Long>> companiesWithPendingThumbnails() {
    return renditions.companiesWithPendingRenditions();
  }

  @Transactional(readOnly = true)
  Mono<List<PendingThumbnail>> pendingIn(long companyId) {
    return renditions.pendingThumbnailsIn(companyId, properties.perRun());
  }

  // Fails, recording nothing, when the rendition is no longer pending: the caller then deletes the bytes.
  @Transactional
  Mono<Void> record(PendingThumbnail pending, StoredThumbnail thumbnail) {
    Rendition rendition = pending.rendition();
    Blob thumbnailBytes = Blob.newBlob(
        rendition.companyId(), thumbnail.storageKey(), thumbnail.sha256(), thumbnail.storedEtag());

    return blobs.add(thumbnailBytes)
        .flatMap(blobId -> renditions.makeReady(rendition, blobId, thumbnail.width(), thumbnail.height()))
        .filter(Boolean::booleanValue)
        .switchIfEmpty(Mono.error(RenditionNotPendingException::new))
        .then();
  }

  @Transactional
  Mono<Void> giveUp(PendingThumbnail pending) {
    return renditions.fail(pending.rendition());
  }

  @Transactional
  Mono<Void> giveBackTheAttempt(PendingThumbnail pending) {
    return renditions.restoreAttempts(pending.rendition());
  }

  @Transactional
  Mono<Void> moveToTheBack(PendingThumbnail pending) {
    return renditions.queueAgain(pending.rendition(), clock.instant());
  }

  @Transactional
  Mono<Void> countAttempt(PendingThumbnail pending) {
    return renditions.countAttempt(pending.rendition());
  }
}

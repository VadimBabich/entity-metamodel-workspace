package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.UnusedBlob;
import io.github.vadimbabich.workspace.store.ContentStore;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// A step that names a company must run for a party of it: row security hides the blobs from any other.
@Service
class BlobSweepService {

  private static final int BLOBS_PER_RUN = 100;

  private final BlobRepository blobs;
  private final ContentStore store;

  BlobSweepService(BlobRepository blobs, ContentStore store) {
    this.blobs = blobs;
    this.store = store;
  }

  @Transactional(readOnly = true)
  Mono<List<Long>> companiesWithUnusedBlobs() {
    return blobs.companiesWithUnusedBlobs();
  }

  @Transactional(readOnly = true)
  Mono<List<UnusedBlob>> unusedIn(long companyId) {
    return blobs.unusedIn(companyId, BLOBS_PER_RUN);
  }

  // The row goes first: its foreign key refuses while a version uses the bytes, and holds back a copy that is about to.
  // A store that fails undoes the row's removal, so the bytes are found again.
  @Transactional
  Mono<Boolean> remove(UnusedBlob unusedBlob) {
    return blobs.delete(unusedBlob)
        .filter(Boolean::booleanValue)
        .delayUntil(_ -> store.delete(unusedBlob.storageKey()))
        .defaultIfEmpty(false);
  }
}

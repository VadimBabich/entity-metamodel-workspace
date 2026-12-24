package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Brings an upload's bytes into the store and judges them. After a refusal the store holds nothing of it. */
@Component
public class ContentUploads {

  private final ContentStore store;
  private final UploadProperties properties;

  ContentUploads(ContentStore store, UploadProperties properties) {
    this.store = store;
    this.properties = properties;
  }

  public Mono<StoredContent> stored(long companyId, String fileName, Upload upload) {
    return Mono.defer(() -> {
      refuseByDeclaredLength(upload.declaredLength());

      return received(newKeyOf(companyId), fileName, upload);
    });
  }

  public Mono<Void> discard(StoredContent content) {
    return store.discard(content.storageKey());
  }

  private Mono<StoredContent> received(String storageKey, String fileName, Upload upload) {
    ReceivedBytes receivedBytes = new ReceivedBytes(
        properties.maxSize().toBytes(), properties.idleTimeout(), properties.timeLimit());

    return store.write(storageKey, upload.declaredLength(), receivedBytes.passing(upload.body()))
        .onErrorMap(receivedBytes::causeOf)
        .map(storedEtag -> contentOf(storageKey, storedEtag, fileName, receivedBytes))
        .flatMap(content -> acceptedOrDiscarded(content, upload.digests()));
  }

  private void refuseByDeclaredLength(OptionalLong declaredLength) {
    long maxBytes = properties.maxSize().toBytes();

    if (declaredLength.isPresent() && declaredLength.getAsLong() > maxBytes) {
      throw ReceivedBytes.tooLarge(maxBytes);
    }

    if (declaredLength.isPresent() && declaredLength.getAsLong() == 0) {
      throw new ProblemConditionException(ProblemCondition.EMPTY_CONTENT);
    }
  }

  // Judged only now: a request whose bytes are all sent can no longer be stopped before the store has them.
  private Mono<StoredContent> acceptedOrDiscarded(StoredContent content, StatedDigests digests) {
    if (content.sizeBytes() == 0) {
      return discardedAndRefused(content, ProblemCondition.EMPTY_CONTENT);
    }

    if (!digests.agreeWith(content.sha256())) {
      return discardedAndRefused(content, ProblemCondition.DIGEST_MISMATCH);
    }

    return Mono.just(content);
  }

  private Mono<StoredContent> discardedAndRefused(StoredContent content, ProblemCondition refusal) {
    return discard(content)
        .then(Mono.error(() -> new ProblemConditionException(refusal)));
  }

  private static StoredContent contentOf(
      String storageKey, String storedEtag, String fileName, ReceivedBytes receivedBytes) {
    DetectedType type = DetectedType.of(receivedBytes.firstBytes(), fileName);

    return new StoredContent(storageKey, storedEtag, receivedBytes.size(), receivedBytes.sha256(), type);
  }

  // The company comes first, so that a tenant's objects can be found and counted by prefix.
  private static String newKeyOf(long companyId) {
    return companyId + "/" + UUID.randomUUID();
  }
}

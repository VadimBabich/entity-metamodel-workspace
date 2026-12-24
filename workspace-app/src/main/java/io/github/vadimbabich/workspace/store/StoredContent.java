package io.github.vadimbabich.workspace.store;

/** Bytes the store holds and no row names yet. The size and the digest are of the bytes received, not of any claim. */
public record StoredContent(String storageKey, String storedEtag, long sizeBytes, String sha256, DetectedType type) {
}

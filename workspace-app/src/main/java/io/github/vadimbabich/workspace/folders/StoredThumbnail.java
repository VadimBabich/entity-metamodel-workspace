package io.github.vadimbabich.workspace.folders;

// Stored, but not yet named by a row.
record StoredThumbnail(String storageKey, String storedEtag, String sha256, int width, int height) {
}

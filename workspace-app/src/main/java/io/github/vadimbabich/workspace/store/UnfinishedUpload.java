package io.github.vadimbabich.workspace.store;

import java.time.Instant;

record UnfinishedUpload(String storageKey, String uploadId, Instant initiatedAt) {
}

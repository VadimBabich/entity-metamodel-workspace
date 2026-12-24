package io.github.vadimbabich.workspace.store;

import java.time.Instant;

record StoredObject(String storageKey, Instant lastModified) {
}

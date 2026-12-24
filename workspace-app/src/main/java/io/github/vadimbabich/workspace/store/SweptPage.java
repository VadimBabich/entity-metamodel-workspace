package io.github.vadimbabich.workspace.store;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

// The application's objects past the grace period may be orphans; foreign keys are never touched.
record SweptPage(List<String> oldOwnKeys, List<String> foreignKeys) {

  static SweptPage of(List<StoredObject> listedObjects, Instant graceEndsAt) {
    List<String> oldOwnKeys = new ArrayList<>();
    List<String> foreignKeys = new ArrayList<>();

    for (StoredObject listedObject : listedObjects) {
      String storageKey = listedObject.storageKey();

      if (StorageKeys.companyOf(storageKey).isEmpty()) {
        foreignKeys.add(storageKey);
      } else if (listedObject.lastModified().isBefore(graceEndsAt)) {
        oldOwnKeys.add(storageKey);
      }
    }

    return new SweptPage(List.copyOf(oldOwnKeys), List.copyOf(foreignKeys));
  }

  List<String> keysNotAmong(List<String> keysNamedByARow) {
    List<String> orphanKeys = new ArrayList<>(oldOwnKeys);

    orphanKeys.removeAll(keysNamedByARow);

    return List.copyOf(orphanKeys);
  }
}

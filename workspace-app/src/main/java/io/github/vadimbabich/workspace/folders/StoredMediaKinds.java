package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.MediaKind;
import java.util.Optional;

// Must match the migration that adds the column: kinds numbered alphabetically from 1, so ordering by code orders by
// name and a new kind takes its alphabetical place. A folder stores 0.
final class StoredMediaKinds {

  private static final short NO_MEDIA_KIND = 0;

  private StoredMediaKinds() {
  }

  static Optional<MediaKind> kindOf(short storedCode) {
    if (storedCode == NO_MEDIA_KIND) {
      return Optional.empty();
    }

    for (MediaKind mediaKind : MediaKind.values()) {
      if (codeOf(mediaKind) == storedCode) {
        return Optional.of(mediaKind);
      }
    }

    throw new IllegalStateException("no media kind is stored as " + storedCode);
  }

  static short codeOf(MediaKind mediaKind) {
    return switch (mediaKind) {
      case AUDIO -> 1;
      case DOCUMENT -> 2;
      case IMAGE -> 3;
      case OTHER -> 4;
      case TEXT -> 5;
      case VIDEO -> 6;
    };
  }
}

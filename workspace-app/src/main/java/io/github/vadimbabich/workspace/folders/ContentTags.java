package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.util.Objects;

// A version never changes, so its id is a strong validator of its bytes.
final class ContentTags {

  private ContentTags() {
  }

  static String tagOf(Version storedVersion) {
    long versionId = Objects.requireNonNull(storedVersion.id());

    return tagOf(versionId);
  }

  static String tagOf(long versionId) {
    return "\"" + WireIdentifiers.wireFormOf(versionId) + "\"";
  }
}

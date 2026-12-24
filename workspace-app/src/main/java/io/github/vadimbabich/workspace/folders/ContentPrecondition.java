package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.ExpectedTags;
import java.util.Optional;
import org.springframework.http.HttpHeaders;

record ContentPrecondition(Optional<ExpectedTags> expectedTags) {

  static ContentPrecondition statedIn(HttpHeaders requestHeaders) {
    return new ContentPrecondition(ExpectedTags.statedByIfMatchIn(requestHeaders));
  }

  boolean holdsFor(Optional<Long> currentVersionId) {
    if (expectedTags.isEmpty()) {
      return true;
    }

    if (currentVersionId.isEmpty()) {
      return false;
    }

    String currentTag = ContentTags.tagOf(currentVersionId.get());

    return expectedTags.get().name(currentTag);
  }
}

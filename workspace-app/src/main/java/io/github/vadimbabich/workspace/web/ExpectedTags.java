package io.github.vadimbabich.workspace.web;

import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;

/** The entity tags an If-Match header names. The comparison is strong, so a weak tag names nothing. */
public record ExpectedTags(List<String> tags) {

  private static final String ANY_CURRENT_REPRESENTATION = "*";

  public ExpectedTags {
    tags = List.copyOf(tags);
  }

  // Empty for an asterisk too: it asks only that the resource exists, which every write checks anyway.
  public static Optional<ExpectedTags> statedByIfMatchIn(HttpHeaders requestHeaders) {
    if (requestHeaders.getFirst(HttpHeaders.IF_MATCH) == null) {
      return Optional.empty();
    }

    List<String> namedTags = tagsNamedByIfMatchIn(requestHeaders);

    if (namedTags.contains(ANY_CURRENT_REPRESENTATION)) {
      return Optional.empty();
    }

    return Optional.of(new ExpectedTags(namedTags));
  }

  public boolean name(String currentTag) {
    return tags.contains(currentTag);
  }

  // Spring throws on a value that is no list of entity tags; such a value names no tag, so the precondition fails.
  private static List<String> tagsNamedByIfMatchIn(HttpHeaders requestHeaders) {
    try {
      return requestHeaders.getIfMatch();
    } catch (IllegalArgumentException _) {
      return List.of();
    }
  }
}

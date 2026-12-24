package io.github.vadimbabich.workspace.query;

import java.util.List;

/**
 * Narrows a listing to items with all of the first names, any of the second, or no tag. Names are as typed; the
 * database folds them.
 */
public record TagFilter(List<String> allOf, List<String> anyOf, boolean untagged) {

  public static final TagFilter NONE = new TagFilter(List.of(), List.of(), false);

  public TagFilter {
    allOf = distinctAndSorted(allOf);
    anyOf = distinctAndSorted(anyOf);
  }

  public boolean isSet() {
    return !allOf.isEmpty() || !anyOf.isEmpty() || untagged;
  }

  // Not shared with ListingFilters: its NONE uses this class's, and a call back would close a class-loading cycle.
  private static List<String> distinctAndSorted(List<String> requestedNames) {
    return requestedNames.stream()
        .distinct()
        .sorted()
        .toList();
  }
}

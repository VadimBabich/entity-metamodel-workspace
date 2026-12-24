package io.github.vadimbabich.workspace.query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a listing is narrowed by. Lists are kept distinct and sorted, so two requests naming the same filters in
 * another order are one query.
 */
public record ListingFilters(
    @Nullable Long sizeAtLeast,
    @Nullable Long sizeAtMost,
    @Nullable Instant createdFrom,
    @Nullable Instant createdBefore,
    @Nullable Instant modifiedFrom,
    @Nullable Instant modifiedBefore,
    List<Short> mediaKindCodes,
    List<String> contentTypes,
    List<String> contentTypePrefixes,
    @Nullable String searchText,
    List<MetadataPair> metadataPairs,
    boolean withThumbnailOnly,
    TagFilter tags) {

  public static final ListingFilters NONE =
      new ListingFilters(null, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of());

  public ListingFilters(
      @Nullable Long sizeAtLeast,
      @Nullable Long sizeAtMost,
      @Nullable Instant createdFrom,
      @Nullable Instant createdBefore,
      @Nullable Instant modifiedFrom,
      @Nullable Instant modifiedBefore,
      List<Short> mediaKindCodes,
      List<String> contentTypes,
      List<String> contentTypePrefixes,
      @Nullable String searchText,
      List<MetadataPair> metadataPairs) {
    this(
        sizeAtLeast, sizeAtMost, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKindCodes, contentTypes,
        contentTypePrefixes, searchText, metadataPairs, false, TagFilter.NONE);
  }

  public ListingFilters {
    mediaKindCodes = distinctAndSorted(mediaKindCodes);
    contentTypes = distinctAndSorted(contentTypes);
    contentTypePrefixes = distinctAndSorted(contentTypePrefixes);
    metadataPairs = distinctAndSorted(metadataPairs);
  }

  public boolean limitsSize() {
    return sizeAtLeast != null || sizeAtMost != null;
  }

  /** The filters that are set, written unambiguously; empty when none is. */
  public String canonicalForm() {
    StringBuilder canonical = new StringBuilder();

    // Labels and layout are frozen: a cursor carries a hash of this text, so any change refuses every cursor issued.
    appendField(canonical, "sizeGte", sizeAtLeast);
    appendField(canonical, "sizeLte", sizeAtMost);
    appendField(canonical, "createdFrom", createdFrom);
    appendField(canonical, "createdBefore", createdBefore);
    appendField(canonical, "modifiedFrom", modifiedFrom);
    appendField(canonical, "modifiedBefore", modifiedBefore);
    appendList(canonical, "mediaKind", mediaKindCodes);
    appendList(canonical, "contentType", contentTypes);
    appendList(canonical, "contentTypePrefix", contentTypePrefixes);
    appendField(canonical, "q", searchText);
    appendList(canonical, "metadata", metadataKeysThenValues());

    if (withThumbnailOnly) {
      appendField(canonical, "hasThumbnail", true);
    }

    appendList(canonical, "tag", tags.allOf());
    appendList(canonical, "tagAny", tags.anyOf());

    if (tags.untagged()) {
      appendField(canonical, "untagged", true);
    }

    return canonical.toString();
  }

  private List<String> metadataKeysThenValues() {
    List<String> keysThenValues = new ArrayList<>();

    for (MetadataPair pair : metadataPairs) {
      keysThenValues.add(pair.keyThenValue());
    }

    return keysThenValues;
  }

  private static void appendField(StringBuilder canonical, String label, @Nullable Object filterSetting) {
    if (filterSetting == null) {
      return;
    }

    canonical.append(label).append(":");
    appendLengthPrefixed(canonical, String.valueOf(filterSetting));
    canonical.append(";");
  }

  private static void appendList(StringBuilder canonical, String label, List<?> filterSettings) {
    if (filterSettings.isEmpty()) {
      return;
    }

    canonical.append(label).append(":").append(filterSettings.size()).append("[");

    for (Object filterSetting : filterSettings) {
      appendLengthPrefixed(canonical, String.valueOf(filterSetting));
    }

    canonical.append("];");
  }

  private static void appendLengthPrefixed(StringBuilder canonical, String text) {
    canonical.append(text.length()).append("#").append(text);
  }

  // distinct() tests equals, not compareTo as a TreeSet would, so two pairs whose key:value reads alike stay two.
  private static <T extends Comparable<? super T>> List<T> distinctAndSorted(List<T> requestedSettings) {
    return requestedSettings.stream()
        .distinct()
        .sorted()
        .toList();
  }
}

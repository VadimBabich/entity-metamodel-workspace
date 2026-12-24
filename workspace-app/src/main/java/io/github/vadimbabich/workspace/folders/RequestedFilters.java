package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.MetadataPair;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

// The components follow the order the contract declares the parameters in, so a handler passes its own in turn.
record RequestedFilters(
    @Nullable String searchText,
    @Nullable Long sizeGte,
    @Nullable Long sizeLte,
    @Nullable OffsetDateTime createdFrom,
    @Nullable OffsetDateTime createdBefore,
    @Nullable OffsetDateTime modifiedFrom,
    @Nullable OffsetDateTime modifiedBefore,
    @Nullable List<@Nullable MediaKind> mediaKinds,
    @Nullable List<@Nullable String> contentTypes,
    @Nullable List<@Nullable String> contentTypePrefixes,
    @Nullable List<@Nullable String> metadata,
    @Nullable Boolean hasThumbnail) {

  ListingFilters toListingFilters() {
    return new ListingFilters(
        sizeGte,
        sizeLte,
        instantOf(createdFrom),
        instantOf(createdBefore),
        instantOf(modifiedFrom),
        instantOf(modifiedBefore),
        mediaKindCodes(),
        lowerCased(contentTypes),
        lowerCased(contentTypePrefixes),
        searchText,
        metadataPairs(),
        withThumbnailOnly());
  }

  private boolean withThumbnailOnly() {
    return isAskedFor(hasThumbnail);
  }

  // "false" would read as the opposite filter, which does not exist.
  private static boolean isAskedFor(@Nullable Boolean flag) {
    if (flag == null) {
      return false;
    }

    if (!flag) {
      throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    }

    return true;
  }

  // A filter that was not given stays null: that is how ListingFilters tells an absent filter from a given one.
  private static @Nullable Instant instantOf(@Nullable OffsetDateTime requestedTime) {
    if (requestedTime == null) {
      return null;
    }

    return requestedTime.toInstant();
  }

  private List<Short> mediaKindCodes() {
    List<Short> storedCodes = new ArrayList<>();

    for (MediaKind mediaKind : givenElementsOf(mediaKinds)) {
      storedCodes.add(StoredMediaKinds.codeOf(mediaKind));
    }

    return List.copyOf(storedCodes);
  }

  private static List<String> lowerCased(@Nullable List<@Nullable String> requestedTexts) {
    List<String> lowerCaseTexts = new ArrayList<>();

    for (String requestedText : givenElementsOf(requestedTexts)) {
      lowerCaseTexts.add(requestedText.toLowerCase(Locale.ROOT));
    }

    return List.copyOf(lowerCaseTexts);
  }

  private List<MetadataPair> metadataPairs() {
    List<MetadataPair> pairs = new ArrayList<>();

    for (String keyThenValue : givenElementsOf(metadata)) {
      pairs.add(MetadataPair.parsed(keyThenValue));
    }

    return List.copyOf(pairs);
  }

  // A list parameter with an empty element, as in "mediaKind=IMAGE," or a repeated "mediaKind=", binds that element
  // as null.
  private static <T> List<T> givenElementsOf(@Nullable List<@Nullable T> requestedElements) {
    if (requestedElements == null) {
      return List.of();
    }

    List<T> givenElements = new ArrayList<>();

    for (T element : requestedElements) {
      if (element == null) {
        throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
      }

      givenElements.add(element);
    }

    return List.copyOf(givenElements);
  }
}

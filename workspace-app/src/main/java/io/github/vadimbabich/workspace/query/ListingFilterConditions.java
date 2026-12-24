package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.Node__;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A listing's filters as conditions on an item. A size bound also limits the listing to files, and a metadata pair or
 * a tag filter also requires that the caller may read the item.
 */
public final class ListingFilterConditions {

  private ListingFilterConditions() {
  }

  /**
   * The conditions an item must meet, always in the same order, so one set of filters is one statement.
   * {@code readableByTheCaller} is used only with a metadata pair or a tag filter.
   */
  public static List<Condition> matching(ListingFilters filters, Condition readableByTheCaller) {
    List<Condition> conditions = new ArrayList<>();

    conditions.addAll(sizeConditions(filters));
    conditions.addAll(timeConditions(filters));
    conditions.addAll(kindAndTypeConditions(filters));
    conditions.addAll(nameConditions(filters));
    conditions.addAll(metadataConditions(filters, readableByTheCaller));
    conditions.addAll(tagConditions(filters.tags(), readableByTheCaller));

    return List.copyOf(conditions);
  }

  private static List<Condition> sizeConditions(ListingFilters filters) {
    List<Condition> conditions = new ArrayList<>();

    if (filters.limitsSize()) {
      conditions.add(Node__.KIND_RANK.is(Node.FILE));
    }

    Long sizeAtLeast = filters.sizeAtLeast();
    if (sizeAtLeast != null) {
      conditions.add(Node__.SIZE_BYTES.gte(sizeAtLeast));
    }

    Long sizeAtMost = filters.sizeAtMost();
    if (sizeAtMost != null) {
      conditions.add(Node__.SIZE_BYTES.lte(sizeAtMost));
    }

    return conditions;
  }

  private static List<Condition> timeConditions(ListingFilters filters) {
    List<Condition> conditions = new ArrayList<>();

    Instant createdFrom = filters.createdFrom();
    if (createdFrom != null) {
      conditions.add(Node__.CREATED_AT.gte(createdFrom));
    }

    Instant createdBefore = filters.createdBefore();
    if (createdBefore != null) {
      conditions.add(Node__.CREATED_AT.lt(createdBefore));
    }

    Instant modifiedFrom = filters.modifiedFrom();
    if (modifiedFrom != null) {
      conditions.add(Node__.MODIFIED_AT.gte(modifiedFrom));
    }

    Instant modifiedBefore = filters.modifiedBefore();
    if (modifiedBefore != null) {
      conditions.add(Node__.MODIFIED_AT.lt(modifiedBefore));
    }

    return conditions;
  }

  private static List<Condition> kindAndTypeConditions(ListingFilters filters) {
    List<Condition> conditions = new ArrayList<>();

    if (!filters.mediaKindCodes().isEmpty()) {
      conditions.add(Node__.MEDIA_KIND.in(filters.mediaKindCodes()));
    }

    if (!filters.contentTypes().isEmpty()) {
      conditions.add(Node__.CONTENT_TYPE.in(filters.contentTypes()));
    }

    if (!filters.contentTypePrefixes().isEmpty()) {
      conditions.add(startsWithAnyOf(filters.contentTypePrefixes()));
    }

    return conditions;
  }

  private static Condition startsWithAnyOf(List<String> contentTypePrefixes) {
    String firstPrefix = contentTypePrefixes.getFirst();
    List<String> otherPrefixes = contentTypePrefixes.subList(1, contentTypePrefixes.size());

    Condition startsWithAPrefix = contentTypeStartsWith(firstPrefix);

    for (String otherPrefix : otherPrefixes) {
      startsWithAPrefix = startsWithAPrefix.or(contentTypeStartsWith(otherPrefix));
    }

    return startsWithAPrefix;
  }

  private static Condition contentTypeStartsWith(String contentTypePrefix) {
    return Node__.CONTENT_TYPE.like(likePrefixOf(contentTypePrefix));
  }

  // The backslash is escaped first: escaped after them, the backslashes just put before % and _ would be doubled.
  private static String likePrefixOf(String literalPrefix) {
    String escapedPrefix = literalPrefix
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_");

    return escapedPrefix + "%";
  }

  private static List<Condition> nameConditions(ListingFilters filters) {
    String searchText = filters.searchText();

    if (searchText == null) {
      return List.of();
    }

    Condition nameResemblesTheSearchText = NameSearch.nameResembles(searchText);

    return List.of(nameResemblesTheSearchText);
  }

  private static List<Condition> metadataConditions(ListingFilters filters, Condition readableByTheCaller) {
    if (filters.metadataPairs().isEmpty()) {
      return List.of();
    }

    List<Condition> conditions = new ArrayList<>();
    conditions.add(readableByTheCaller);

    for (MetadataPair pair : filters.metadataPairs()) {
      conditions.add(MetadataSearch.holdsPair(pair));
    }

    return conditions;
  }

  private static List<Condition> tagConditions(TagFilter tags, Condition readableByTheCaller) {
    if (!tags.isSet()) {
      return List.of();
    }

    List<Condition> conditions = new ArrayList<>();
    conditions.add(readableByTheCaller);

    for (String tagName : tags.allOf()) {
      conditions.add(TagSearch.carries(tagName));
    }

    if (!tags.anyOf().isEmpty()) {
      conditions.add(carriesAnyOf(tags.anyOf()));
    }

    if (tags.untagged()) {
      conditions.add(TagSearch.carriesNoTag());
    }

    return conditions;
  }

  private static Condition carriesAnyOf(List<String> tagNames) {
    String firstName = tagNames.getFirst();
    List<String> otherNames = tagNames.subList(1, tagNames.size());

    Condition carriesOne = TagSearch.carries(firstName);

    for (String otherName : otherNames) {
      carriesOne = carriesOne.or(TagSearch.carries(otherName));
    }

    return carriesOne;
  }
}

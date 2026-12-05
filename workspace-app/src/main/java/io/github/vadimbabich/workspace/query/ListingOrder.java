package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.SortOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The orders a listing offers, folders first in each; a page resumes after its anchor by one row comparison on the
 * order's index. The closest match has no index, since none orders by distance, so its page sorts the matches.
 */
public enum ListingOrder {

  // Cursors issued while this was the only order are bound to its first identifier, so it keeps that one.
  NAME_ASCENDING("FOLDERS_FIRST_BY_NAME", Key.NAME, Direction.ASCENDING, Direction.ASCENDING, "node_listing"),
  NAME_DESCENDING(Key.NAME, Direction.DESCENDING, Direction.DESCENDING, "node_listing_by_name_descending"),
  SIZE_ASCENDING(Key.SIZE, Direction.ASCENDING, Direction.ASCENDING, "node_listing_by_size"),
  SIZE_DESCENDING(Key.SIZE, Direction.DESCENDING, Direction.ASCENDING, "node_listing_by_size_descending"),
  SIZE_ASCENDING_NAME_DESCENDING(
      Key.SIZE, Direction.ASCENDING, Direction.DESCENDING, "node_listing_by_size_name_descending"),
  SIZE_DESCENDING_NAME_DESCENDING(
      Key.SIZE, Direction.DESCENDING, Direction.DESCENDING, "node_listing_by_size_descending_name_descending"),
  MODIFIED_ASCENDING(Key.MODIFIED, Direction.ASCENDING, Direction.ASCENDING, "node_listing_by_modified"),
  MODIFIED_DESCENDING(
      Key.MODIFIED, Direction.DESCENDING, Direction.ASCENDING, "node_listing_by_modified_descending"),
  MODIFIED_ASCENDING_NAME_DESCENDING(
      Key.MODIFIED, Direction.ASCENDING, Direction.DESCENDING, "node_listing_by_modified_name_descending"),
  MODIFIED_DESCENDING_NAME_DESCENDING(
      Key.MODIFIED, Direction.DESCENDING, Direction.DESCENDING,
      "node_listing_by_modified_descending_name_descending"),
  TYPE_ASCENDING(Key.TYPE, Direction.ASCENDING, Direction.ASCENDING, "node_listing_by_type"),
  TYPE_DESCENDING(Key.TYPE, Direction.DESCENDING, Direction.ASCENDING, "node_listing_by_type_descending"),
  TYPE_ASCENDING_NAME_DESCENDING(
      Key.TYPE, Direction.ASCENDING, Direction.DESCENDING, "node_listing_by_type_name_descending"),
  TYPE_DESCENDING_NAME_DESCENDING(
      Key.TYPE, Direction.DESCENDING, Direction.DESCENDING, "node_listing_by_type_descending_name_descending"),
  CLOSEST_MATCH(Seek.AFTER, OrderColumn.KIND, OrderColumn.DISTANCE_TO_SEARCH, OrderColumn.NAME, OrderColumn.ID);

  // What a listing is sorted by before the name. A name cannot be reversed, so the other keys turn around it.
  enum Key {
    NAME(List.of(), List.of()),
    SIZE(List.of(OrderColumn.SIZE), List.of(OrderColumn.SIZE_REVERSED)),
    MODIFIED(List.of(OrderColumn.MODIFIED), List.of(OrderColumn.MODIFIED_REVERSED)),
    TYPE(List.of(OrderColumn.TYPE), List.of(OrderColumn.TYPE_REVERSED));

    private final List<OrderColumn> runningWithTheName;
    private final List<OrderColumn> runningAgainstTheName;

    Key(List<OrderColumn> runningWithTheName, List<OrderColumn> runningAgainstTheName) {
      this.runningWithTheName = runningWithTheName;
      this.runningAgainstTheName = runningAgainstTheName;
    }
  }

  enum Direction {
    ASCENDING,
    DESCENDING
  }

  enum Seek {
    AFTER(">"),
    BEFORE("<");

    private final String comparison;

    Seek(String comparison) {
      this.comparison = comparison;
    }

    String comparison() {
      return comparison;
    }
  }

  private final @Nullable String keptIdentifier;
  private final Seek seek;
  private final @Nullable String indexName;
  private final List<OrderColumn> columns;

  ListingOrder(Seek seek, OrderColumn... columns) {
    this.keptIdentifier = null;
    this.seek = seek;
    this.indexName = null;
    this.columns = List.of(columns);
  }

  ListingOrder(Key key, Direction direction, Direction nameDirection, String indexName) {
    this(null, key, direction, nameDirection, indexName);
  }

  ListingOrder(
      @Nullable String keptIdentifier, Key key, Direction direction, Direction nameDirection, String indexName) {
    this.keptIdentifier = keptIdentifier;
    this.seek = seekFollowing(nameDirection);
    this.indexName = indexName;
    this.columns = columnsOf(key, direction, nameDirection);
  }

  public String identifier() {
    if (keptIdentifier != null) {
      return keptIdentifier;
    }

    return name();
  }

  public Optional<String> indexName() {
    return Optional.ofNullable(indexName);
  }

  public SortOrder[] sortOrders(@Nullable String searchText) {
    SortOrder[] sortOrders = new SortOrder[columns.size()];

    for (int position = 0; position < columns.size(); position++) {
      sortOrders[position] = sortOrderOf(columns.get(position), searchText);
    }

    return sortOrders;
  }

  boolean usesSearchText() {
    for (OrderColumn column : columns) {
      if (column.usesSearchText()) {
        return true;
      }
    }

    return false;
  }

  Seek seek() {
    return seek;
  }

  List<OrderColumn> columns() {
    return columns;
  }

  private SortOrder sortOrderOf(OrderColumn column, @Nullable String searchText) {
    if (seek == Seek.AFTER) {
      return column.ascending(searchText);
    }

    return column.descending(searchText);
  }

  // The index is walked the way the name runs: forward for an ascending name, backward for a descending one.
  private static Seek seekFollowing(Direction nameDirection) {
    if (nameDirection == Direction.ASCENDING) {
      return Seek.AFTER;
    }

    return Seek.BEFORE;
  }

  // Folders stay first whichever way the index is walked, so the kind turns with the name; a key that runs against
  // the name takes its reversed column.
  private static List<OrderColumn> columnsOf(Key key, Direction direction, Direction nameDirection) {
    List<OrderColumn> columns = new ArrayList<>();

    if (nameDirection == Direction.ASCENDING) {
      columns.add(OrderColumn.KIND);
    } else {
      columns.add(OrderColumn.KIND_REVERSED);
    }

    if (direction == nameDirection) {
      columns.addAll(key.runningWithTheName);
    } else {
      columns.addAll(key.runningAgainstTheName);
    }

    columns.add(OrderColumn.NAME);
    columns.add(OrderColumn.ID);

    return List.copyOf(columns);
  }
}

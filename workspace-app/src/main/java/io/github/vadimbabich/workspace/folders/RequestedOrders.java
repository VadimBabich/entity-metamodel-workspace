package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.ListingSortKey;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

final class RequestedOrders {

  private RequestedOrders() {
  }

  static ListingOrder orderOf(@Nullable List<@Nullable ListingSortKey> requestedKeys, @Nullable String searchText) {
    List<ListingSortKey> sortKeys = givenKeysOf(requestedKeys);

    if (sortKeys.isEmpty()) {
      return orderWithoutASort(searchText);
    }

    if (sortKeys.size() == 1) {
      return orderOfOneKey(sortKeys.getFirst());
    }

    return orderOfAKeyThenName(sortKeys.get(0), sortKeys.get(1));
  }

  private static ListingOrder orderWithoutASort(@Nullable String searchText) {
    if (searchText != null) {
      return ListingOrder.CLOSEST_MATCH;
    }

    return ListingOrder.NAME_ASCENDING;
  }

  private static ListingOrder orderOfOneKey(ListingSortKey sortKey) {
    return switch (sortKey) {
      case NAME -> ListingOrder.NAME_ASCENDING;
      case _NAME -> ListingOrder.NAME_DESCENDING;
      case SIZE -> ListingOrder.SIZE_ASCENDING;
      case _SIZE -> ListingOrder.SIZE_DESCENDING;
      case MODIFIED -> ListingOrder.MODIFIED_ASCENDING;
      case _MODIFIED -> ListingOrder.MODIFIED_DESCENDING;
      case TYPE -> ListingOrder.TYPE_ASCENDING;
      case _TYPE -> ListingOrder.TYPE_DESCENDING;
    };
  }

  private static ListingOrder orderOfAKeyThenName(ListingSortKey firstKey, ListingSortKey secondKey) {
    if (firstKey == ListingSortKey.NAME || firstKey == ListingSortKey._NAME) {
      throw unsupportedSort();
    }

    // Every order of one key already breaks its ties by ascending name, so "size,name" is the order of size alone.
    return switch (secondKey) {
      case NAME -> orderOfOneKey(firstKey);
      case _NAME -> orderOfAKeyThenNameDescending(firstKey);
      case SIZE, _SIZE, MODIFIED, _MODIFIED, TYPE, _TYPE -> throw unsupportedSort();
    };
  }

  private static ListingOrder orderOfAKeyThenNameDescending(ListingSortKey firstKey) {
    return switch (firstKey) {
      case SIZE -> ListingOrder.SIZE_ASCENDING_NAME_DESCENDING;
      case _SIZE -> ListingOrder.SIZE_DESCENDING_NAME_DESCENDING;
      case MODIFIED -> ListingOrder.MODIFIED_ASCENDING_NAME_DESCENDING;
      case _MODIFIED -> ListingOrder.MODIFIED_DESCENDING_NAME_DESCENDING;
      case TYPE -> ListingOrder.TYPE_ASCENDING_NAME_DESCENDING;
      case _TYPE -> ListingOrder.TYPE_DESCENDING_NAME_DESCENDING;
      case NAME, _NAME -> throw unsupportedSort();
    };
  }

  // An empty key, as in "sort=," or a repeated "sort=", binds as null: it names no key this listing offers.
  private static List<ListingSortKey> givenKeysOf(@Nullable List<@Nullable ListingSortKey> requestedKeys) {
    if (requestedKeys == null) {
      return List.of();
    }

    List<ListingSortKey> givenKeys = new ArrayList<>();

    for (ListingSortKey requestedKey : requestedKeys) {
      if (requestedKey == null) {
        throw unsupportedSort();
      }

      givenKeys.add(requestedKey);
    }

    return List.copyOf(givenKeys);
  }

  private static ProblemConditionException unsupportedSort() {
    return new ProblemConditionException(ProblemCondition.UNSUPPORTED_SORT);
  }
}

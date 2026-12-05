package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.contract.model.ListingSortKey;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class RequestedOrdersTest {

  @Test
  void noSortListsByName() {
    assertThat(RequestedOrders.orderOf(null, null)).isEqualTo(ListingOrder.NAME_ASCENDING);
    assertThat(RequestedOrders.orderOf(List.of(), null)).isEqualTo(ListingOrder.NAME_ASCENDING);
  }

  @ParameterizedTest
  @EnumSource(ListingSortKey.class)
  void everySortKeyAloneNamesAnOrder(ListingSortKey sortKey) {
    assertThat(RequestedOrders.orderOf(List.of(sortKey), null)).isNotNull();
  }

  static Stream<Arguments> offeredPairs() {
    return Stream.of(
        Arguments.of(ListingSortKey.SIZE, ListingSortKey.NAME, ListingOrder.SIZE_ASCENDING),
        Arguments.of(ListingSortKey._SIZE, ListingSortKey.NAME, ListingOrder.SIZE_DESCENDING),
        Arguments.of(ListingSortKey.SIZE, ListingSortKey._NAME, ListingOrder.SIZE_ASCENDING_NAME_DESCENDING),
        Arguments.of(ListingSortKey._SIZE, ListingSortKey._NAME, ListingOrder.SIZE_DESCENDING_NAME_DESCENDING),
        Arguments.of(ListingSortKey.MODIFIED, ListingSortKey.NAME, ListingOrder.MODIFIED_ASCENDING),
        Arguments.of(ListingSortKey._MODIFIED, ListingSortKey.NAME, ListingOrder.MODIFIED_DESCENDING),
        Arguments.of(ListingSortKey.MODIFIED, ListingSortKey._NAME, ListingOrder.MODIFIED_ASCENDING_NAME_DESCENDING),
        Arguments.of(ListingSortKey._MODIFIED, ListingSortKey._NAME,
            ListingOrder.MODIFIED_DESCENDING_NAME_DESCENDING),
        Arguments.of(ListingSortKey.TYPE, ListingSortKey.NAME, ListingOrder.TYPE_ASCENDING),
        Arguments.of(ListingSortKey._TYPE, ListingSortKey.NAME, ListingOrder.TYPE_DESCENDING),
        Arguments.of(ListingSortKey.TYPE, ListingSortKey._NAME, ListingOrder.TYPE_ASCENDING_NAME_DESCENDING),
        Arguments.of(ListingSortKey._TYPE, ListingSortKey._NAME, ListingOrder.TYPE_DESCENDING_NAME_DESCENDING));
  }

  @ParameterizedTest
  @MethodSource("offeredPairs")
  void aKeyThenNameNamesItsOrder(ListingSortKey firstKey, ListingSortKey secondKey, ListingOrder expectedOrder) {
    assertThat(RequestedOrders.orderOf(List.of(firstKey, secondKey), null)).isEqualTo(expectedOrder);
  }

  static Stream<Arguments> pairsNotOffered() {
    return Stream.of(
        Arguments.of(ListingSortKey.NAME, ListingSortKey.SIZE),
        Arguments.of(ListingSortKey._NAME, ListingSortKey.NAME),
        Arguments.of(ListingSortKey.SIZE, ListingSortKey.MODIFIED),
        Arguments.of(ListingSortKey.SIZE, ListingSortKey.SIZE));
  }

  @ParameterizedTest
  @MethodSource("pairsNotOffered")
  void anyOtherPairIsRefusedAsUnsupported(ListingSortKey firstKey, ListingSortKey secondKey) {
    List<ListingSortKey> pairNotOffered = List.of(firstKey, secondKey);

    assertThatThrownBy(() -> RequestedOrders.orderOf(pairNotOffered, null))
        .isInstanceOf(ProblemConditionException.class)
        .hasMessageContaining("unsupported-sort");
  }
}

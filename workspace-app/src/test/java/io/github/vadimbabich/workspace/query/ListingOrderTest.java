package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.query.ListingOrder.Seek;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("What each listing order is made of")
class ListingOrderTest {

  static Stream<Arguments> everyOrder() {
    return Stream.of(
        Arguments.of(ListingOrder.NAME_ASCENDING, "FOLDERS_FIRST_BY_NAME", Seek.AFTER, "node_listing",
            List.of(OrderColumn.KIND, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.NAME_DESCENDING, "NAME_DESCENDING", Seek.BEFORE, "node_listing_by_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.SIZE_ASCENDING, "SIZE_ASCENDING", Seek.AFTER, "node_listing_by_size",
            List.of(OrderColumn.KIND, OrderColumn.SIZE, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.SIZE_DESCENDING, "SIZE_DESCENDING", Seek.AFTER, "node_listing_by_size_descending",
            List.of(OrderColumn.KIND, OrderColumn.SIZE_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.SIZE_ASCENDING_NAME_DESCENDING, "SIZE_ASCENDING_NAME_DESCENDING", Seek.BEFORE, "node_listing_by_size_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.SIZE_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.SIZE_DESCENDING_NAME_DESCENDING, "SIZE_DESCENDING_NAME_DESCENDING", Seek.BEFORE, "node_listing_by_size_descending_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.SIZE, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.MODIFIED_ASCENDING, "MODIFIED_ASCENDING", Seek.AFTER, "node_listing_by_modified",
            List.of(OrderColumn.KIND, OrderColumn.MODIFIED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.MODIFIED_DESCENDING, "MODIFIED_DESCENDING", Seek.AFTER, "node_listing_by_modified_descending",
            List.of(OrderColumn.KIND, OrderColumn.MODIFIED_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.MODIFIED_ASCENDING_NAME_DESCENDING, "MODIFIED_ASCENDING_NAME_DESCENDING", Seek.BEFORE, "node_listing_by_modified_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.MODIFIED_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.MODIFIED_DESCENDING_NAME_DESCENDING, "MODIFIED_DESCENDING_NAME_DESCENDING", Seek.BEFORE, "node_listing_by_modified_descending_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.MODIFIED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.TYPE_ASCENDING, "TYPE_ASCENDING", Seek.AFTER, "node_listing_by_type",
            List.of(OrderColumn.KIND, OrderColumn.TYPE, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.TYPE_DESCENDING, "TYPE_DESCENDING", Seek.AFTER, "node_listing_by_type_descending",
            List.of(OrderColumn.KIND, OrderColumn.TYPE_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.TYPE_ASCENDING_NAME_DESCENDING, "TYPE_ASCENDING_NAME_DESCENDING", Seek.BEFORE, "node_listing_by_type_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.TYPE_REVERSED, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.TYPE_DESCENDING_NAME_DESCENDING, "TYPE_DESCENDING_NAME_DESCENDING", Seek.BEFORE, "node_listing_by_type_descending_name_descending",
            List.of(OrderColumn.KIND_REVERSED, OrderColumn.TYPE, OrderColumn.NAME, OrderColumn.ID)),
        Arguments.of(ListingOrder.CLOSEST_MATCH, "CLOSEST_MATCH", Seek.AFTER, null,
            List.of(OrderColumn.KIND, OrderColumn.DISTANCE_TO_SEARCH, OrderColumn.NAME, OrderColumn.ID)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("everyOrder")
  @DisplayName("an order keeps its identifier, its seek, its index and its columns")
  void anOrderKeepsItsIdentifierSeekIndexAndColumns(
      ListingOrder order, String identifier, Seek seek, @Nullable String indexName, List<OrderColumn> columns) {
    assertThat(order.identifier()).isEqualTo(identifier);
    assertThat(order.seek()).isEqualTo(seek);
    assertThat(order.indexName()).isEqualTo(Optional.ofNullable(indexName));
    assertThat(order.columns()).containsExactlyElementsOf(columns);
  }

  @Test
  @DisplayName("the table above names every order")
  void theTableNamesEveryOrder() {
    assertThat(everyOrder().map(arguments -> arguments.get()[0])).containsExactlyInAnyOrder(ListingOrder.values());
  }
}

package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.RenderedStatement;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.Node__;
import org.junit.jupiter.api.Test;
import org.springframework.data.r2dbc.dialect.PostgresDialect;
import org.springframework.data.r2dbc.mapping.R2dbcMappingContext;

class ListingKeysetTest {

  private static final long ANCHOR_ID = 42;

  private final R2dbcMappingContext mappingContext = new R2dbcMappingContext();
  private final ListingKeyset listingKeyset = new ListingKeyset(mappingContext);
  private final QueryRenderer renderer = new QueryRenderer(mappingContext, PostgresDialect.INSTANCE);

  @Test
  void aPageResumesAfterItsAnchorRowInFolderNameAndIdOrder() {
    RenderedStatement statement = renderedPageAfterTheAnchor(ListingOrder.NAME_ASCENDING);

    assertThat(statement.sql()).endsWith(
        " WHERE (\"node\".\"kind_rank\", \"node\".\"name\", \"node\".\"node_id\")"
            + " > (select anchor.kind_rank, anchor.name, anchor.node_id from node anchor where anchor.node_id = $1)");
    assertThat(statement.values()).containsExactly(ANCHOR_ID);
  }

  @Test
  void aPageInAnOrderOfMixedDirectionsResumesBeforeItsAnchorOnTheReversedColumns() {
    RenderedStatement statement = renderedPageAfterTheAnchor(ListingOrder.SIZE_ASCENDING_NAME_DESCENDING);

    assertThat(statement.sql()).endsWith(
        " WHERE (\"node\".\"kind_rank_reversed\", \"node\".\"size_bytes_reversed\", \"node\".\"name\","
            + " \"node\".\"node_id\")"
            + " < (select anchor.kind_rank_reversed, anchor.size_bytes_reversed, anchor.name, anchor.node_id"
            + " from node anchor where anchor.node_id = $1)");
    assertThat(statement.values()).containsExactly(ANCHOR_ID);
  }

  @Test
  void aReversedOrderComparesItsStoredReversedColumnsAndNoExpression() {
    RenderedStatement statement = renderedPageAfterTheAnchor(ListingOrder.MODIFIED_DESCENDING);

    assertThat(statement.sql())
        .contains("\"node\".\"modified_at_reversed\"", "anchor.modified_at_reversed")
        .doesNotContain("epoch", "(-");
  }

  @Test
  void aClosestMatchPageResumesByTheDistanceToTheBoundSearchTextOnBothSides() {
    FluentSelect<Node> afterTheAnchor = FluentSelect.from(Node__.ENTITY)
        .where(listingKeyset.after(ListingOrder.CLOSEST_MATCH, ANCHOR_ID, "report"));

    RenderedStatement statement = renderer.render(afterTheAnchor);

    assertThat(statement.sql()).endsWith(
        " WHERE (\"node\".\"kind_rank\", ($1 <<-> \"node\".\"name\"), \"node\".\"name\", \"node\".\"node_id\")"
            + " > (select anchor.kind_rank, ($2 <<-> anchor.name), anchor.name, anchor.node_id"
            + " from node anchor where anchor.node_id = $3)");
    assertThat(statement.values()).containsExactly("report", "report", ANCHOR_ID);
  }

  private RenderedStatement renderedPageAfterTheAnchor(ListingOrder order) {
    FluentSelect<Node> afterTheAnchor = FluentSelect.from(Node__.ENTITY)
        .where(listingKeyset.after(order, ANCHOR_ID, null));

    return renderer.render(afterTheAnchor);
  }
}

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

class ListingOrderTest {

  private static final long ANCHOR_ID = 42;

  private final R2dbcMappingContext mappingContext = new R2dbcMappingContext();
  private final ListingOrder listingOrder = new ListingOrder(mappingContext);
  private final QueryRenderer renderer = new QueryRenderer(mappingContext, PostgresDialect.INSTANCE);

  @Test
  void aPageResumesAfterItsAnchorRowInFolderNameAndIdOrder() {
    FluentSelect<Node> afterTheAnchor = FluentSelect.from(Node__.ENTITY)
        .where(listingOrder.after(ANCHOR_ID));

    RenderedStatement statement = renderer.render(afterTheAnchor);

    assertThat(statement.sql()).endsWith(
        " WHERE (\"node\".\"kind_rank\", \"node\".\"name\", \"node\".\"node_id\")"
            + " > (select anchor.kind_rank, anchor.name, anchor.node_id from node anchor where anchor.node_id = $1)");
    assertThat(statement.values()).containsExactly(ANCHOR_ID);
  }
}

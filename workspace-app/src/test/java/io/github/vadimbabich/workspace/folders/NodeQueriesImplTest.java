package io.github.vadimbabich.workspace.folders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.entitymetamodel.runtime.NonUniqueRowException;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.query.ListingKeyset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class NodeQueriesImplTest {

  private final MetamodelQueryExecutor executor = mock(MetamodelQueryExecutor.class);
  private final NodeQueriesImpl nodes =
      new NodeQueriesImpl(executor, mock(QueryRenderer.class), mock(ListingKeyset.class));

  @Test
  @DisplayName("an item read that finds two rows fails as the broken invariant it is, for the service's generic 500")
  void anItemReadFindingTwoRowsFailsAsABrokenInvariant() {
    when(executor.one(any(), any())).thenReturn(Mono.error(new NonUniqueRowException("two rows for node 7")));

    StepVerifier.create(nodes.visibleItem(1, 7))
        .expectError(NonUniqueRowException.class)
        .verify();
  }
}

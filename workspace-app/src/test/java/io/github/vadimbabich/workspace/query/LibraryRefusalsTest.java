package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.CriteriaAdapter;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.RenderedStatement;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.Node__;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.r2dbc.dialect.PostgresDialect;
import org.springframework.data.r2dbc.mapping.R2dbcMappingContext;
import org.springframework.data.relational.core.query.Criteria;

@DisplayName("What the library refuses, and a Criteria it adapts")
class LibraryRefusalsTest {

  private static final int DEEPEST_CONDITION_RENDERED = 32;

  private final R2dbcMappingContext mappingContext = new R2dbcMappingContext();
  private final QueryRenderer renderer = new QueryRenderer(mappingContext, PostgresDialect.INSTANCE);
  private final CriteriaAdapter criteriaAdapter = new CriteriaAdapter(mappingContext);

  @Test
  @DisplayName("depth: a condition nested 32 deep renders")
  void aConditionNestedThirtyTwoDeepRenders() {
    FluentSelect<Node> deepestRendered = FluentSelect.from(Node__.ENTITY)
        .where(negatedTimes(DEEPEST_CONDITION_RENDERED));

    assertThat(renderer.render(deepestRendered).sql()).contains("NOT");
  }

  @Test
  @DisplayName("depth: a condition nested 33 deep is refused, naming the depth and the limit")
  void aConditionNestedThirtyThreeDeepIsRefusedNamingDepthAndLimit() {
    FluentSelect<Node> oneTooDeep = FluentSelect.from(Node__.ENTITY)
        .where(negatedTimes(DEEPEST_CONDITION_RENDERED + 1));

    assertThatThrownBy(() -> renderer.render(oneTooDeep))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("33")
        .hasMessageContaining("32");
  }

  @Test
  @DisplayName("CriteriaAdapter: a Criteria over property names taken from the metamodel becomes a bound condition")
  void aCriteriaOverMetamodelNamesBecomesABoundCondition() {
    Criteria largeTextFiles = Criteria.where(Node__.SIZE_BYTES.name()).greaterThanOrEquals(500L)
        .and(Node__.NAME.name()).like("%.txt");

    Optional<Condition> adapted = criteriaAdapter.toCondition(largeTextFiles, Node__.ENTITY);

    assertThat(adapted).isPresent();
    RenderedStatement statement = renderer.render(FluentSelect.from(Node__.ENTITY).where(adapted.get()));
    assertThat(statement.sql()).endsWith(
        " WHERE (\"node\".\"size_bytes\" >= $1) AND (\"node\".\"name\" LIKE $2)");
    assertThat(statement.values()).containsExactly(500L, "%.txt");
  }

  @Test
  @DisplayName("CriteriaAdapter: an empty Criteria restricts nothing")
  void anEmptyCriteriaRestrictsNothing() {
    assertThat(criteriaAdapter.toCondition(Criteria.empty(), Node__.ENTITY)).isEmpty();
  }

  @Test
  @DisplayName("CriteriaAdapter: a name that is no property of the entity is refused")
  void aNameThatIsNoPropertyIsRefused() {
    Criteria byAnUnknownName = Criteria.where("password").is("secret");

    assertThatThrownBy(() -> criteriaAdapter.toCondition(byAnUnknownName, Node__.ENTITY))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("persists no property named 'password'");
  }

  @Test
  @DisplayName("CriteriaAdapter: a column name is refused in favour of its property")
  void aColumnNameIsRefusedInFavourOfItsProperty() {
    Criteria byAColumnName = Criteria.where("size_bytes").is(1L);

    assertThatThrownBy(() -> criteriaAdapter.toCondition(byAColumnName, Node__.ENTITY))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("name the property instead");
  }

  private static Condition negatedTimes(int depth) {
    Condition nested = Node__.NAME.is("report.pdf");

    for (int level = 0; level < depth; level++) {
      nested = nested.not();
    }

    return nested;
  }
}

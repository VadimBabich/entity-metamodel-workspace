package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.ExpressionSort;
import io.github.vadimbabich.entitymetamodel.runtime.PropertyRef;
import io.github.vadimbabich.entitymetamodel.runtime.SortOrder;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.Node__;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.data.relational.core.mapping.RelationalMappingContext;

// A reversed column lets an order of mixed directions seek with one row comparison, since a name cannot be negated.
// It is stored, not computed: under row security the planner gives an index only leakproof conditions.
enum OrderColumn {

  KIND(Node__.KIND_RANK),
  KIND_REVERSED(Node__.KIND_RANK_REVERSED),
  NAME(Node__.NAME),
  SIZE(Node__.SIZE_BYTES),
  SIZE_REVERSED(Node__.SIZE_BYTES_REVERSED),
  MODIFIED(Node__.MODIFIED_AT),
  MODIFIED_REVERSED(Node__.MODIFIED_AT_REVERSED),
  TYPE(Node__.MEDIA_KIND),
  TYPE_REVERSED(Node__.MEDIA_KIND_REVERSED),
  DISTANCE_TO_SEARCH(Node__.NAME, "(%2$s <<-> %1$s)"),
  ID(Node__.ID);

  // A column's SQL is a format template: %1$s is where the column goes, %2$s where the search text goes.
  private static final String THE_COLUMN_ALONE = "%1$s";

  private final PropertyRef<Node, ?> property;
  private final String sqlTemplate;
  private final boolean ordersBySearchText;

  OrderColumn(PropertyRef<Node, ?> property) {
    this.property = property;
    this.sqlTemplate = THE_COLUMN_ALONE;
    this.ordersBySearchText = false;
  }

  OrderColumn(PropertyRef<Node, ?> property, String searchTemplate) {
    this.property = property;
    this.sqlTemplate = searchTemplate;
    this.ordersBySearchText = true;
  }

  boolean usesSearchText() {
    return ordersBySearchText;
  }

  Object columnArgument() {
    return property;
  }

  SortOrder ascending(@Nullable String searchText) {
    if (ordersBySearchText) {
      return ExpressionSort.asc(expressionOfTheRow(searchText));
    }

    return property.asc();
  }

  SortOrder descending(@Nullable String searchText) {
    if (ordersBySearchText) {
      return ExpressionSort.desc(expressionOfTheRow(searchText));
    }

    return property.desc();
  }

  String placeholderSql(int argumentPosition, String searchPlaceholder) {
    String columnPlaceholder = "{" + argumentPosition + "}";

    return sqlWith(columnPlaceholder, searchPlaceholder);
  }

  String anchorSql(RelationalMappingContext mappingContext, String searchPlaceholder) {
    String anchorColumn = "anchor." + property.columnName(mappingContext);

    return sqlWith(anchorColumn, searchPlaceholder);
  }

  private SqlExpr expressionOfTheRow(@Nullable String searchText) {
    String requiredSearchText = Objects.requireNonNull(searchText, name() + " orders by a search text");
    String rowExpression = sqlWith("{0}", "{1}");

    return SqlExpr.raw(rowExpression, property, requiredSearchText);
  }

  private String sqlWith(String columnSql, String searchSql) {
    return sqlTemplate.formatted(columnSql, searchSql);
  }
}

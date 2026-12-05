package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.Node__;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.data.relational.core.mapping.RelationalMappingContext;
import org.springframework.data.relational.core.sql.IdentifierProcessing;
import org.springframework.stereotype.Component;

/**
 * The condition that resumes a listing after an item, in the listing's order. Each order's fragment is built once
 * from its columns and holds no request input; the anchor's id is bound.
 */
@Component
public class ListingKeyset {

  private final Map<ListingOrder, String> keysetSqlByOrder = new EnumMap<>(ListingOrder.class);

  ListingKeyset(RelationalMappingContext mappingContext) {
    for (ListingOrder order : ListingOrder.values()) {
      keysetSqlByOrder.put(order, keysetSql(order, mappingContext));
    }
  }

  public Condition after(ListingOrder order, long anchorId, @Nullable String searchText) {
    List<Object> fragmentArguments = new ArrayList<>();

    for (OrderColumn column : order.columns()) {
      fragmentArguments.add(column.columnArgument());
    }

    fragmentArguments.add(anchorId);

    if (order.usesSearchText()) {
      fragmentArguments.add(Objects.requireNonNull(searchText, order + " resumes by a search text"));
    }

    return SqlExpr.raw(keysetSqlByOrder.get(order), fragmentArguments.toArray());
  }

  private static String keysetSql(ListingOrder order, RelationalMappingContext mappingContext) {
    List<OrderColumn> columns = order.columns();

    String rowKey = rowKeySql(columns);
    String anchorKey = anchorKeySql(columns, mappingContext);

    return rowKey + " " + order.seek().comparison() + " " + anchorKey;
  }

  private static String rowKeySql(List<OrderColumn> columns) {
    List<String> rowColumns = new ArrayList<>();

    for (int position = 0; position < columns.size(); position++) {
      rowColumns.add(columns.get(position).placeholderSql(position, searchPlaceholder(columns)));
    }

    return "(" + String.join(", ", rowColumns) + ")";
  }

  private static String anchorKeySql(List<OrderColumn> columns, RelationalMappingContext mappingContext) {
    String nodeTable = mappingContext.getRequiredPersistentEntity(Node.class)
        .getQualifiedTableName()
        .toSql(IdentifierProcessing.NONE);
    String idColumn = Node__.ID.columnName(mappingContext);

    List<String> anchorColumns = new ArrayList<>();

    for (OrderColumn column : columns) {
      anchorColumns.add(column.anchorSql(mappingContext, searchPlaceholder(columns)));
    }

    return "(select " + String.join(", ", anchorColumns)
        + " from " + nodeTable + " anchor"
        + " where anchor." + idColumn + " = " + anchorPlaceholder(columns) + ")";
  }

  // The placeholders count the arguments in the order after() adds them: the order's columns from {0}, then the
  // anchor's id, then the search text. Moving one without the other binds a value to the wrong place.
  private static String anchorPlaceholder(List<OrderColumn> columns) {
    return "{" + columns.size() + "}";
  }

  private static String searchPlaceholder(List<OrderColumn> columns) {
    return "{" + (columns.size() + 1) + "}";
  }
}

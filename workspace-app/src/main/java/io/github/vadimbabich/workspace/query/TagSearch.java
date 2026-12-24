package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node__;

// Subqueries, not joins: a join lists an item once for each tag it carries, and PostgreSQL refuses distinct beside the
// closest-name order.
final class TagSearch {

  private static final String ITEM_CARRIES_THE_TAG = """
      exists (
        select 1
        from item_tag carried
        join tag carried_tag
          on carried_tag.company_id = carried.company_id and carried_tag.tag_id = carried.tag_id
        where carried.company_id = {0}
          and carried.node_id = {1}
          and carried_tag.name_key = node_name_key({2}::text))""";

  private static final String ITEM_CARRIES_NO_TAG = """
      not exists (
        select 1
        from item_tag carried
        where carried.company_id = {0} and carried.node_id = {1})""";

  private TagSearch() {
  }

  static Condition carries(String tagName) {
    return SqlExpr.raw(ITEM_CARRIES_THE_TAG, Node__.COMPANY_ID, Node__.ID, tagName);
  }

  static Condition carriesNoTag() {
    return SqlExpr.raw(ITEM_CARRIES_NO_TAG, Node__.COMPANY_ID, Node__.ID);
  }
}

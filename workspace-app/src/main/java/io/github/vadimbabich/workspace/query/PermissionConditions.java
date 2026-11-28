package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;

/**
 * How an item meets its permission row. The join names the parent and the company as well as the id: on the id alone
 * the planner walks the folder's path once per row instead of once per page.
 */
public final class PermissionConditions {

  private PermissionConditions() {
  }

  public static Condition permissionOfTheItem() {
    return NodePermission__.NODE_ID.eq(Node__.ID)
        .and(NodePermission__.PARENT_ID.eq(Node__.PARENT_ID))
        .and(NodePermission__.COMPANY_ID.eq(Node__.COMPANY_ID));
  }
}

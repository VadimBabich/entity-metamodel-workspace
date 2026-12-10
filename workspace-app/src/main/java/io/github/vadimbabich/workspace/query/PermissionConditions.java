package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.domain.SharedPermission__;
import io.github.vadimbabich.workspace.domain.SubtreePermission__;

/** How a listed item meets the row that says what the caller may do with it. */
public final class PermissionConditions {

  private PermissionConditions() {
  }

  /**
   * The join names the parent and the company as well as the id: on the id alone the planner walks the folder's path
   * once per row instead of once per page.
   */
  public static Condition permissionOfTheItem() {
    Condition sameItem = NodePermission__.NODE_ID.eq(Node__.ID);
    Condition sameParent = NodePermission__.PARENT_ID.eq(Node__.PARENT_ID);
    Condition sameCompany = NodePermission__.COMPANY_ID.eq(Node__.COMPANY_ID);

    return sameItem.and(sameParent).and(sameCompany);
  }

  /**
   * The root is part of the join: the view offers every folder as a root, and read without one it would walk the
   * subtree of each.
   */
  public static Condition permissionOfTheItemBelow(long rootId) {
    Condition belowTheRoot = SubtreePermission__.ROOT_ID.is(rootId);
    Condition sameItem = SubtreePermission__.NODE_ID.eq(Node__.ID);

    return belowTheRoot.and(sameItem);
  }

  public static Condition permissionOfTheSharedItem() {
    Condition sameItem = SharedPermission__.NODE_ID.eq(Node__.ID);
    Condition sameCompany = SharedPermission__.COMPANY_ID.eq(Node__.COMPANY_ID);

    return sameItem.and(sameCompany);
  }
}

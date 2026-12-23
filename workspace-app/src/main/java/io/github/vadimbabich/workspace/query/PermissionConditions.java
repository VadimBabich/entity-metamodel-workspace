package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.domain.RestorePermission__;
import io.github.vadimbabich.workspace.domain.SharedPermission__;
import io.github.vadimbabich.workspace.domain.SubtreePermission__;
import io.github.vadimbabich.workspace.domain.TrashPermission__;

/** Join conditions between a listed item and the caller's permissions on it. */
public final class PermissionConditions {

  private PermissionConditions() {
  }

  /**
   * Names the parent and the company as well: on the id alone the planner walks the folder's path once per row
   * instead of once per page.
   */
  public static Condition permissionOfTheItem() {
    Condition sameItem = NodePermission__.NODE_ID.eq(Node__.ID);
    Condition sameParent = NodePermission__.PARENT_ID.eq(Node__.PARENT_ID);
    Condition sameCompany = NodePermission__.COMPANY_ID.eq(Node__.COMPANY_ID);

    return sameItem.and(sameParent).and(sameCompany);
  }

  /** The view offers every folder as a root, so a join without one would walk the subtree of each. */
  public static Condition permissionOfTheItemBelow(long rootId) {
    Condition belowTheRoot = SubtreePermission__.ROOT_ID.is(rootId);
    Condition sameItem = SubtreePermission__.NODE_ID.eq(Node__.ID);

    return belowTheRoot.and(sameItem);
  }

  /** Names the parent and the company for the reason {@link #permissionOfTheItem()} gives. */
  public static Condition restorePermissionOfTheItem() {
    Condition sameItem = RestorePermission__.NODE_ID.eq(Node__.ID);
    Condition sameParent = RestorePermission__.PARENT_ID.eq(Node__.PARENT_ID);
    Condition sameCompany = RestorePermission__.COMPANY_ID.eq(Node__.COMPANY_ID);

    return sameItem.and(sameParent).and(sameCompany);
  }

  public static Condition permissionOfTheTrashedItem() {
    Condition sameItem = TrashPermission__.NODE_ID.eq(Node__.ID);
    Condition sameCompany = TrashPermission__.COMPANY_ID.eq(Node__.COMPANY_ID);

    return sameItem.and(sameCompany);
  }

  public static Condition permissionOfTheSharedItem() {
    Condition sameItem = SharedPermission__.NODE_ID.eq(Node__.ID);
    Condition sameCompany = SharedPermission__.COMPANY_ID.eq(Node__.COMPANY_ID);

    return sameItem.and(sameCompany);
  }
}

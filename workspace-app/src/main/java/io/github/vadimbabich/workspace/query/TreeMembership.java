package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node__;

/**
 * Conditions on where an item lies in the tree. The folder and the limits are bound, never written into the fragment.
 */
public final class TreeMembership {

  private static final String REACHED_BELOW_THE_ROOT =
      "{0} in (select reached.node_id from acl.listable_folders({1}, {2}, {3}) reached where reached.node_id <> {1})";

  private static final String LIES_WITHIN = "node_lies_within({0}, {1}, {2})";

  private TreeMembership() {
  }

  /**
   * A folder the caller may list, at most {@code depth} levels below {@code rootId}. The walk stops after {@code
   * foldersSought} folders, nearest levels first.
   */
  public static Condition isAListableFolderBelow(long rootId, int depth, int foldersSought) {
    // One more, because the walk returns the root first and the fragment leaves it out.
    int rowsOfTheWalk = foldersSought + 1;

    return SqlExpr.raw(REACHED_BELOW_THE_ROOT, Node__.ID, rootId, depth, rowsOfTheWalk);
  }

  /** Includes the folder itself, and items the caller may not see. */
  public static Condition liesWithin(long folderId) {
    return SqlExpr.raw(LIES_WITHIN, Node__.COMPANY_ID, Node__.ID, folderId);
  }
}

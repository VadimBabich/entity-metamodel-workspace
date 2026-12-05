package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node__;

/**
 * Membership of a folder's bounded tree: the folders browsing reaches below it, found by the database's walk. The
 * folder, the depth and the row limit are bound, never written into the fragment.
 */
public final class TreeMembership {

  private static final String REACHED_BELOW_THE_ROOT =
      "{0} in (select reached.node_id from acl.listable_folders({1}, {2}, {3}) reached where reached.node_id <> {1})";

  private TreeMembership() {
  }

  /**
   * A folder the caller may list, at most {@code depth} levels below {@code rootId}. The walk stops after
   * {@code foldersSought} folders, nearest levels first.
   */
  public static Condition isAListableFolderBelow(long rootId, int depth, int foldersSought) {
    // The walk's first row is the root itself, which the fragment leaves out, so it reads one row more than is sought.
    int rowsOfTheWalk = foldersSought + 1;

    return SqlExpr.raw(REACHED_BELOW_THE_ROOT, Node__.ID, rootId, depth, rowsOfTheWalk);
  }
}

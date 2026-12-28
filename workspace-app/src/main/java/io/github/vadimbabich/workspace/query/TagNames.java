package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Tag__;

/**
 * Compares tag names as their unique key does, ignoring case and Unicode form. The database folds both sides, so the
 * rule has one definition.
 */
public final class TagNames {

  private static final String KEY_IS_THE_FOLD_OF_THE_NAME = "{0} = node_name_key({1})";
  private static final String KEY_IS_LIKE_THE_FOLD_OF_THE_PATTERN = "{0} like node_name_key({1})";

  private TagNames() {
  }

  public static Condition isNamed(String name) {
    return SqlExpr.raw(KEY_IS_THE_FOLD_OF_THE_NAME, Tag__.NAME_KEY, name);
  }

  // The database folds the pattern after it is escaped: the fold leaves the backslashes, % and _ as they are.
  public static Condition beginsWith(String prefix) {
    return SqlExpr.raw(KEY_IS_LIKE_THE_FOLD_OF_THE_PATTERN, Tag__.NAME_KEY, LikePatterns.prefixOf(prefix));
  }
}

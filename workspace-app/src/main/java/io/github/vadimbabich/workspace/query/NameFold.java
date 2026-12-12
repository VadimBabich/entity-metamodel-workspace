package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node__;

/**
 * Compares names as the unique index does, ignoring case and Unicode form. The database folds the bound name, so
 * the comparison and the index share one definition.
 */
public final class NameFold {

  private static final String KEY_IS_THE_FOLD_OF_THE_NAME = "{0} = node_name_key({1})";

  private NameFold() {
  }

  public static Condition isTheSameNameAs(String name) {
    return SqlExpr.raw(KEY_IS_THE_FOLD_OF_THE_NAME, Node__.NAME_KEY, name);
  }
}

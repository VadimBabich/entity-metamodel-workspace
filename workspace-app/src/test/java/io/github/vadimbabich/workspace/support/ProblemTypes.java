package io.github.vadimbabich.workspace.support;

public final class ProblemTypes {

  public static final String BASE = "https://vadimbabich.github.io/entity-metamodel-workspace/problems/";
  public static final String ITEM_NOT_FOUND = BASE + "item-not-found";
  public static final String PERMISSION_DENIED = BASE + "permission-denied";
  public static final String INVALID_REQUEST = BASE + "invalid-request";
  public static final String INVALID_CURSOR = BASE + "invalid-cursor";
  public static final String CURSOR_OF_ANOTHER_QUERY = BASE + "cursor-of-another-query";
  public static final String UNSUPPORTED_SORT = BASE + "unsupported-sort";

  private ProblemTypes() {
  }
}

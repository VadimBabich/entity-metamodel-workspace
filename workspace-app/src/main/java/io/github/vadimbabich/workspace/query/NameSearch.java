package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node__;

// The similarity threshold is the connection's, set in application.yaml. The text is bound, never written into the
// fragment.
final class NameSearch {

  // <% is not symmetric: it asks whether its left side resembles a stretch of its right, so the search text goes left.
  private static final String SEARCH_TEXT_RESEMBLES_A_WORD_OF_THE_NAME = "{0} <% {1}";

  private NameSearch() {
  }

  static Condition nameResembles(String searchText) {
    return SqlExpr.raw(SEARCH_TEXT_RESEMBLES_A_WORD_OF_THE_NAME, searchText, Node__.NAME);
  }
}

package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.Node__;

// Key and value are bound and the database builds the JSON from them, so neither enters the fragment or is parsed
// as JSON here.
final class MetadataSearch {

  private static final String METADATA_HOLDS_THE_PAIR = "{0} @> jsonb_build_object({1}::text, {2}::text)";

  private MetadataSearch() {
  }

  static Condition holdsPair(MetadataPair pair) {
    return SqlExpr.raw(METADATA_HOLDS_THE_PAIR, Node__.USER_METADATA, pair.key(), pair.pairValue());
  }
}

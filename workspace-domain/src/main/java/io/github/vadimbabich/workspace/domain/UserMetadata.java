package io.github.vadimbabich.workspace.domain;

import java.util.Map;

/** The string pairs users set on an item, stored in the item's own row as one JSON object. */
public record UserMetadata(Map<String, String> pairs) {

  public UserMetadata {
    pairs = Map.copyOf(pairs);
  }
}

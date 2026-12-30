package io.github.vadimbabich.workspace.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** One JSON object of an audit record, its members in their stored order. A member may be null: an old value often is. */
public record AuditMembers(Map<String, @Nullable Object> members) {

  // Not Map.copyOf, which refuses a null value.
  public AuditMembers {
    members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
  }
}

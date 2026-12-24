package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// What turns an item's policies into the requested ones. A policy is told by its attributes; one requested as it is
// appears nowhere, so it keeps who set it and when.
record PolicyReplacement(List<AccessPolicy> removed, List<LevelChange> changed, List<RequestedPolicy> added) {

  PolicyReplacement {
    removed = List.copyOf(removed);
    changed = List.copyOf(changed);
    added = List.copyOf(added);
  }

  static PolicyReplacement of(List<AccessPolicy> currentPolicies, RequestedPolicies requested) {
    Map<RequiredAttributes, AccessPolicy> notRequestedYet = new LinkedHashMap<>();

    for (AccessPolicy currentPolicy : currentPolicies) {
      notRequestedYet.put(currentPolicy.attributes(), currentPolicy);
    }

    List<LevelChange> changed = new ArrayList<>();
    List<RequestedPolicy> added = new ArrayList<>();

    for (RequestedPolicy requestedPolicy : requested.policies()) {
      AccessPolicy currentPolicy = notRequestedYet.remove(requestedPolicy.attributes());

      if (currentPolicy == null) {
        added.add(requestedPolicy);
        continue;
      }

      if (currentPolicy.level() != requestedPolicy.level()) {
        changed.add(new LevelChange(currentPolicy, requestedPolicy.level()));
      }
    }

    return new PolicyReplacement(List.copyOf(notRequestedYet.values()), changed, added);
  }

  record LevelChange(AccessPolicy policy, short newLevel) {
  }
}

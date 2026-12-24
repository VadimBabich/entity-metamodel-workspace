package io.github.vadimbabich.workspace.folders;

import java.util.List;

@FunctionalInterface
interface PolicyPrecondition {

  boolean holdsFor(List<SetPolicy> currentPolicies);
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.AccessLevel;
import io.github.vadimbabich.workspace.contract.model.ItemPolicies;
import io.github.vadimbabich.workspace.contract.model.ItemPolicy;
import io.github.vadimbabich.workspace.contract.model.PolicyAttributes;
import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.query.ActorName;
import io.github.vadimbabich.workspace.web.Actors;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

final class PolicyRepresentations {

  private PolicyRepresentations() {
  }

  static ItemPolicies policiesOf(List<SetPolicy> setPolicies) {
    List<ItemPolicy> policies = new ArrayList<>();

    for (SetPolicy setPolicy : setPolicies) {
      policies.add(toContract(setPolicy));
    }

    return new ItemPolicies(policies);
  }

  private static ItemPolicy toContract(SetPolicy setPolicy) {
    AccessPolicy storedPolicy = setPolicy.policy();

    if (!storedPolicy.attributes().nameAtMostOneUser()) {
      throw new IllegalStateException(
          "policy " + storedPolicy.id() + " names an attribute the API cannot show; shown without it, it would read "
              + "as a policy for everyone");
    }

    PolicyAttributes attributes = toContract(storedPolicy.attributes());
    AccessLevel level = PolicyLevels.levelOf(storedPolicy.level());
    OffsetDateTime setAt = NodePages.utcOf(storedPolicy.givenAt());

    ItemPolicy policy = new ItemPolicy(attributes, level, setAt);

    if (storedPolicy.givenBy() != null) {
      ActorName knownSetter = setPolicy.setter().orElse(null);
      policy.setSetBy(Actors.actorOf(storedPolicy.givenBy(), knownSetter));
    }

    return policy;
  }

  private static PolicyAttributes toContract(RequiredAttributes storedAttributes) {
    PolicyAttributes attributes = new PolicyAttributes();

    storedAttributes.subject().ifPresent(attributes::setSubject);

    return attributes;
  }
}

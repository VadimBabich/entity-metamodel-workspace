package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.NewItemPolicies;
import io.github.vadimbabich.workspace.contract.model.NewItemPolicy;
import io.github.vadimbabich.workspace.contract.model.PolicyAttributes;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.web.error.InvalidInput;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// An item holds one policy per set of attributes, so a request that sends two for the same set does not say which.
record RequestedPolicies(List<RequestedPolicy> policies) {

  private static final String MEMBER = "/policies/";

  RequestedPolicies {
    policies = List.copyOf(policies);
  }

  static RequestedPolicies of(NewItemPolicies body) {
    List<RequestedPolicy> policies = new ArrayList<>();
    Set<RequiredAttributes> attributesAlreadySent = new HashSet<>();

    for (NewItemPolicy sentPolicy : body.getPolicies()) {
      RequiredAttributes attributes = storedFormOf(sentPolicy.getAttributes());

      if (!attributesAlreadySent.add(attributes)) {
        throw repeatedAt(policies.size());
      }

      short level = PolicyLevels.storedLevelOf(sentPolicy.getLevel());

      policies.add(new RequestedPolicy(attributes, level));
    }

    return new RequestedPolicies(policies);
  }

  private static RequiredAttributes storedFormOf(PolicyAttributes sentAttributes) {
    String subject = sentAttributes.getSubject();

    if (subject == null) {
      return RequiredAttributes.ofEveryone();
    }

    return RequiredAttributes.ofUser(subject);
  }

  private static ProblemConditionException repeatedAt(int position) {
    InvalidInput repeatedPolicy = InvalidInput.repeatedAttributesAt(MEMBER + position);

    return ProblemConditionException.invalidAt(ProblemCondition.INVALID_REQUEST, repeatedPolicy);
  }
}

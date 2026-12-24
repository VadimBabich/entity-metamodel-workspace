package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.ItemPolicies;
import io.github.vadimbabich.workspace.web.ExpectedTags;
import io.github.vadimbabich.workspace.web.RepresentationTags;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

// A replacement answers with the representation and tag a read would give, so a client's next If-Match is what it read.
@Component
class PolicyTags {

  private final RepresentationTags tags;

  PolicyTags(RepresentationTags tags) {
    this.tags = tags;
  }

  ItemPolicies withTheirTag(List<SetPolicy> setPolicies, ServerWebExchange exchange) {
    ItemPolicies policies = PolicyRepresentations.policiesOf(setPolicies);
    HttpHeaders responseHeaders = exchange.getResponse().getHeaders();

    responseHeaders.setETag(tags.strongTagOf(policies));

    return policies;
  }

  Optional<PolicyPrecondition> statedByIfMatchIn(HttpHeaders requestHeaders) {
    Optional<ExpectedTags> statedTags = ExpectedTags.statedByIfMatchIn(requestHeaders);

    if (statedTags.isEmpty()) {
      return Optional.empty();
    }

    ExpectedTags expectedTags = statedTags.get();

    return Optional.of(currentPolicies -> areNamedBy(expectedTags, currentPolicies));
  }

  private boolean areNamedBy(ExpectedTags expectedTags, List<SetPolicy> currentPolicies) {
    String currentTag = tags.strongTagOf(PolicyRepresentations.policiesOf(currentPolicies));

    return expectedTags.name(currentTag);
  }
}

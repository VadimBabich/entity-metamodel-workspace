package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.PoliciesApi;
import io.github.vadimbabich.workspace.contract.model.ItemPolicies;
import io.github.vadimbabich.workspace.contract.model.NewItemPolicies;
import io.github.vadimbabich.workspace.contract.model.NewOwner;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class ItemPoliciesController implements PoliciesApi {

  private final ItemPolicyService policies;
  private final ItemHandOverService handOvers;
  private final PolicyTags policyTags;

  ItemPoliciesController(ItemPolicyService policies, ItemHandOverService handOvers, PolicyTags policyTags) {
    this.policies = policies;
    this.handOvers = handOvers;
    this.policyTags = policyTags;
  }

  @Override
  public Mono<ItemPolicies> getItemPolicies(String itemId, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> policies.policiesOf(caller, storedItemId))
        .map(setPolicies -> policyTags.withTheirTag(setPolicies, exchange));
  }

  @Override
  public Mono<ItemPolicies> replaceItemPolicies(
      String itemId, Mono<NewItemPolicies> newItemPolicies, @Nullable String ifMatch, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);
    Mono<RequestedPolicies> requestedPolicies = newItemPolicies.map(RequestedPolicies::of);
    PolicyPrecondition expectation = expectationIn(exchange);

    return Caller.current()
        .zipWith(requestedPolicies,
            (caller, requested) -> policies.replacePolicies(caller, storedItemId, requested, expectation))
        .flatMap(replacedPolicies -> replacedPolicies)
        .map(setPolicies -> policyTags.withTheirTag(setPolicies, exchange));
  }

  @Override
  public Mono<Void> handOverItem(String itemId, Mono<NewOwner> newOwner, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .zipWith(newOwner, (caller, named) -> handOvers.handOver(caller, storedItemId, named.getSubject()))
        .flatMap(handingOver -> handingOver);
  }

  private PolicyPrecondition expectationIn(ServerWebExchange exchange) {
    HttpHeaders requestHeaders = exchange.getRequest().getHeaders();
    PolicyPrecondition anyPolicies = _ -> true;

    return policyTags.statedByIfMatchIn(requestHeaders).orElse(anyPolicies);
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.folders.PolicyReplacement.LevelChange;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
class ItemPolicyService {

  private final NodeRepository nodes;
  private final AccessPolicyRepository policies;

  ItemPolicyService(NodeRepository nodes, AccessPolicyRepository policies) {
    this.nodes = nodes;
    this.policies = policies;
  }

  @Transactional(readOnly = true)
  Mono<List<SetPolicy>> policiesOf(Caller caller, long itemId) {
    return assignableItem(caller, itemId)
        .then(Mono.defer(() -> policies.policiesSetOn(caller.companyId(), itemId)));
  }

  // The item's row is held before its policies are read, so two replacements of one item run one after the other and
  // the later starts from, and is compared with, what the earlier left.
  @Transactional
  Mono<List<SetPolicy>> replacePolicies(
      Caller caller, long itemId, RequestedPolicies requested, PolicyPrecondition expectation) {
    return assignableItem(caller, itemId)
        .then(Mono.defer(() -> heldLiveItem(caller, itemId)))
        .then(Mono.defer(() -> assignableItemOnceHeld(caller, itemId)))
        .then(Mono.defer(() -> replaced(caller, itemId, requested, expectation)))
        .then(Mono.defer(() -> stillAssignableItem(caller, itemId)))
        .then(Mono.defer(() -> policies.policiesSetOn(caller.companyId(), itemId)));
  }

  private Mono<Void> assignableItem(Caller caller, long itemId) {
    return nodes.visibleItem(caller.companyId(), itemId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .flatMap(visibleItem -> grantedOrRefused(visibleItem.capabilities().canAssign(), visibleItem))
        .then();
  }

  // Not redundant: the request may have waited for the row, and only a later statement sees the caller's right
  // withdrawn meanwhile. The check after the replacement would miss it: the new policies may give the caller assign.
  private Mono<Void> assignableItemOnceHeld(Caller caller, long itemId) {
    return assignableItem(caller, itemId);
  }

  // Refuses a replacement that takes the right from the caller, who could not read the answer.
  private Mono<Void> stillAssignableItem(Caller caller, long itemId) {
    return assignableItem(caller, itemId);
  }

  private Mono<Void> heldLiveItem(Caller caller, long itemId) {
    return confirmedOr(nodes.holdLiveItem(caller.companyId(), itemId), ProblemCondition.ITEM_NOT_FOUND);
  }

  private Mono<Void> replaced(
      Caller caller, long itemId, RequestedPolicies requested, PolicyPrecondition expectation) {
    return policies.policiesSetOn(caller.companyId(), itemId)
        .filter(expectation::holdsFor)
        .switchIfEmpty(refused(ProblemCondition.PRECONDITION_FAILED))
        .map(currentPolicies -> PolicyReplacement.of(storedPoliciesOf(currentPolicies), requested))
        .flatMap(replacement -> applied(caller, itemId, replacement));
  }

  private Mono<Void> applied(Caller caller, long itemId, PolicyReplacement replacement) {
    Mono<Void> removed = Flux.fromIterable(replacement.removed())
        .concatMap(policy -> policies.remove(caller.companyId(), idOf(policy)))
        .then();
    Mono<Void> changed = Flux.fromIterable(replacement.changed())
        .concatMap(change -> levelSet(caller, change))
        .then();
    Mono<Void> added = Flux.fromIterable(replacement.added())
        .concatMap(requestedPolicy -> policies.set(newPolicyOn(itemId, requestedPolicy, caller)))
        .then();

    return removed
        .then(changed)
        .then(added);
  }

  private Mono<Void> levelSet(Caller caller, LevelChange change) {
    return policies.setLevel(caller.companyId(), idOf(change.policy()), change.newLevel(), caller.sub());
  }

  private static AccessPolicy newPolicyOn(long itemId, RequestedPolicy requestedPolicy, Caller caller) {
    return AccessPolicy.newlySet(
        caller.companyId(), itemId, requestedPolicy.attributes(), requestedPolicy.level(), caller.sub());
  }

  private static List<AccessPolicy> storedPoliciesOf(List<SetPolicy> setPolicies) {
    List<AccessPolicy> storedPolicies = new ArrayList<>();

    for (SetPolicy setPolicy : setPolicies) {
      storedPolicies.add(setPolicy.policy());
    }

    return storedPolicies;
  }

  private static long idOf(AccessPolicy storedPolicy) {
    return Objects.requireNonNull(storedPolicy.id());
  }
}

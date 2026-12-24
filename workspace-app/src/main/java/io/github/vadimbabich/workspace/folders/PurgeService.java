package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.operations.OperationService;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class PurgeService {

  private final NodeRepository nodes;
  private final RemovableItems removableItems;
  private final OperationService operations;

  PurgeService(NodeRepository nodes, RemovableItems removableItems, OperationService operations) {
    this.nodes = nodes;
    this.removableItems = removableItems;
    this.operations = operations;
  }

  // Empty when the item was removed at once. No check follows, as one does after a trash or a restore: nothing is
  // left to judge.
  @Transactional
  Mono<Operation> purge(Caller caller, long itemId) {
    return nodes.purgeableItem(caller.companyId(), itemId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .delayUntil(_ -> removableItems.withAllInside(caller, itemId))
        .flatMap(trashedItem -> purgedOrAccepted(caller, trashedItem));
  }

  private Mono<Operation> purgedOrAccepted(Caller caller, PurgeableItem trashedItem) {
    if (Boolean.TRUE.equals(trashedItem.holdsItems())) {
      return operations.acceptPurgeOf(caller, trashedItem);
    }

    return purgedAtOnce(caller, trashedItem);
  }

  private Mono<Operation> purgedAtOnce(Caller caller, PurgeableItem trashedItem) {
    Mono<Boolean> purged = nodes.purgeIfTrashedAt(
        caller.companyId(), trashedItem.nodeId(), trashedItem.trashedAt());

    return confirmedOr(BusyTags.refusedWhileBusy(purged), ProblemCondition.ITEM_NOT_FOUND)
        .then(Mono.empty());
  }
}

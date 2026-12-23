package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.operations.OperationService;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// A step that names a company must run for a party of it: row security hides the items from any other.
@Service
class TrashSweepService {

  private final NodeRepository nodes;
  private final OperationService operations;
  private final TrashProperties properties;

  TrashSweepService(NodeRepository nodes, OperationService operations, TrashProperties properties) {
    this.nodes = nodes;
    this.operations = operations;
    this.properties = properties;
  }

  // The item is removed and the operation finished together, so a failure leaves both as they were.
  @Transactional
  Mono<Void> purgeAccepted(Operation pendingPurge) {
    return nodes.purgeIfTrashedAt(pendingPurge.companyId(), pendingPurge.itemId(), pendingPurge.itemTrashedAt())
        .flatMap(purged -> finished(pendingPurge, purged));
  }

  @Transactional(readOnly = true)
  Mono<List<Long>> companiesHoldingTrashOlderThan(Instant trashedBefore) {
    return nodes.companiesHoldingTrashOlderThan(trashedBefore);
  }

  @Transactional(readOnly = true)
  Mono<List<PurgeableItem>> longestTrashedIn(long companyId, Instant trashedBefore) {
    return nodes.longestTrashedIn(companyId, trashedBefore, properties.purgesPerRun());
  }

  @Transactional
  Mono<Boolean> purgeExpired(PurgeableItem expiredItem, Instant trashedBefore) {
    return nodes.purgeIfTrashedBefore(expiredItem.companyId(), expiredItem.nodeId(), trashedBefore);
  }

  // Not purged: the item was restored or removed after the request was accepted.
  private Mono<Void> finished(Operation pendingPurge, boolean purged) {
    if (purged) {
      return operations.succeeded(pendingPurge);
    }

    return operations.refused(pendingPurge, ProblemCondition.ITEM_NOT_FOUND);
  }
}

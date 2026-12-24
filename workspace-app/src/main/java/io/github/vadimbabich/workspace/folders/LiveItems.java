package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
class LiveItems {

  private final NodeRepository nodes;

  LiveItems(NodeRepository nodes) {
    this.nodes = nodes;
  }

  Mono<VisibleNode> visibleItemOrNotFound(Caller caller, long itemId) {
    return nodes.visibleItem(caller.companyId(), itemId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND));
  }

  Mono<Void> heldLiveItem(Caller caller, long itemId) {
    return confirmedOr(nodes.holdLiveItem(caller.companyId(), itemId), ProblemCondition.ITEM_NOT_FOUND);
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.RemovalPermission;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Judges a trashed item as if it were live, but gives no level below a trashed folder.
@Component
class RemovableItems {

  private final NodeRepository nodes;

  RemovableItems(NodeRepository nodes) {
    this.nodes = nodes;
  }

  Mono<RemovalPermission> withAllInside(Caller caller, long itemId) {
    return item(caller, itemId)
        .flatMap(RemovableItems::removableWithContentOrRefused);
  }

  Mono<RemovalPermission> item(Caller caller, long itemId) {
    return nodes.removalPermission(caller.companyId(), itemId)
        .filter(removal -> Boolean.TRUE.equals(removal.visible()))
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .flatMap(removal -> grantedOrRefused(removal.canDelete(), removal));
  }

  private static Mono<RemovalPermission> removableWithContentOrRefused(RemovalPermission removal) {
    return grantedOrRefused(removal.canDeleteContent(), removal);
  }
}

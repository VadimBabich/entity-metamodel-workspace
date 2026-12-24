package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.directory.AppUserRepository;
import io.github.vadimbabich.workspace.directory.InactiveUserRepository;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class ItemHandOverService {

  private final NodeRepository nodes;
  private final AppUserRepository users;
  private final InactiveUserRepository inactiveUsers;

  ItemHandOverService(NodeRepository nodes, AppUserRepository users, InactiveUserRepository inactiveUsers) {
    this.nodes = nodes;
    this.users = users;
    this.inactiveUsers = inactiveUsers;
  }

  @Transactional
  Mono<Void> handOver(Caller caller, long itemId, String newOwner) {
    return itemToHandOver(caller, itemId)
        .then(Mono.defer(() -> activeUserOfTheCompany(caller, newOwner)))
        .then(Mono.defer(() -> heldLiveItem(caller, itemId)))
        .then(Mono.defer(() -> itemToHandOverOnceHeld(caller, itemId)))
        .then(Mono.defer(() -> nodes.handOver(caller.companyId(), itemId, newOwner)));
  }

  private Mono<Void> itemToHandOver(Caller caller, long itemId) {
    return nodes.visibleItem(caller.companyId(), itemId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .then(Mono.defer(() -> confirmedOr(
            nodes.mayBeHandedOver(caller.companyId(), itemId), ProblemCondition.PERMISSION_DENIED)));
  }

  private Mono<Void> itemToHandOverOnceHeld(Caller caller, long itemId) {
    return itemToHandOver(caller, itemId);
  }

  private Mono<Void> activeUserOfTheCompany(Caller caller, String subject) {
    return users.withSub(subject)
        .filter(knownUser -> knownUser.companyId() == caller.companyId())
        .switchIfEmpty(refused(ProblemCondition.NEW_OWNER_UNSUITABLE))
        .then(Mono.defer(() -> inactiveUsers.isMarked(caller.companyId(), subject)))
        .filter(marked -> !marked)
        .switchIfEmpty(refused(ProblemCondition.NEW_OWNER_UNSUITABLE))
        .then();
  }

  private Mono<Void> heldLiveItem(Caller caller, long itemId) {
    return confirmedOr(nodes.holdLiveItem(caller.companyId(), itemId), ProblemCondition.ITEM_NOT_FOUND);
  }
}

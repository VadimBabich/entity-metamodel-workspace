package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Nodes.idOf;
import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.RemovalPermission;
import io.github.vadimbabich.workspace.domain.RestorePermission;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.time.Clock;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class TrashService {

  private final NodeRepository nodes;
  private final ItemService items;
  private final RemovableItems removableItems;
  private final Clock clock;

  TrashService(NodeRepository nodes, ItemService items, RemovableItems removableItems, Clock clock) {
    this.nodes = nodes;
    this.items = items;
    this.removableItems = removableItems;
    this.clock = clock;
  }

  @Transactional
  Mono<Void> trash(Caller caller, long itemId, FolderContent content) {
    return removableItem(caller, itemId, content)
        .flatMap(_ -> trashed(caller, itemId))
        .then(Mono.defer(() -> stillRemovable(caller, itemId, content)))
        .then();
  }

  @Transactional
  Mono<Void> trashIfCurrent(Caller caller, long itemId, FolderContent content, ItemPrecondition expectation) {
    return removableItem(caller, itemId, content)
        .filter(expectation::holdsFor)
        .switchIfEmpty(refused(ProblemCondition.PRECONDITION_FAILED))
        .flatMap(currentItem -> trashedAtItsRevision(caller, currentItem))
        .then(Mono.defer(() -> stillRemovable(caller, itemId, content)))
        .then();
  }

  @Transactional
  Mono<ReadItem> restore(Caller caller, long itemId) {
    return nodes.trashedItem(caller.companyId(), itemId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .delayUntil(trashedItem -> restorableOrRefused(trashedItem.permission()))
        .delayUntil(trashedItem -> heldLiveFolderOf(caller, trashedItem.node()))
        .flatMap(trashedItem -> restored(caller, trashedItem.node()))
        .then(Mono.defer(() -> stillRestorable(caller, itemId)))
        .then(Mono.defer(() -> items.itemById(caller, itemId)));
  }

  private Mono<ReadItem> removableItem(Caller caller, long itemId, FolderContent content) {
    return items.itemById(caller, itemId)
        .delayUntil(_ -> removable(caller, itemId, content));
  }

  // Not redundant: the mark may wait for another transaction, and only a later statement sees a policy lowered or an
  // item created inside meanwhile.
  private Mono<RemovalPermission> stillRemovable(Caller caller, long itemId, FolderContent content) {
    return removable(caller, itemId, content);
  }

  private Mono<RemovalPermission> removable(Caller caller, long itemId, FolderContent content) {
    return removableItems.item(caller, itemId)
        .flatMap(removal -> removableWithContentOrRefused(removal, content));
  }

  private static Mono<RemovalPermission> removableWithContentOrRefused(
      RemovalPermission removal, FolderContent content) {
    if (!Boolean.TRUE.equals(removal.hasContent())) {
      return Mono.just(removal);
    }

    if (content == FolderContent.REFUSES_THE_REMOVAL) {
      return refused(ProblemCondition.FOLDER_NOT_EMPTY);
    }

    return grantedOrRefused(removal.canDeleteContent(), removal);
  }

  private Mono<Void> trashed(Caller caller, long itemId) {
    Mono<Boolean> trashed = nodes.trash(caller.companyId(), itemId, clock.instant());

    return confirmedOr(trashed, ProblemCondition.ITEM_NOT_FOUND);
  }

  private Mono<Void> trashedAtItsRevision(Caller caller, ReadItem currentItem) {
    Node item = currentItem.visibleNode().node();
    long revisionRead = Objects.requireNonNull(item.revision());
    Mono<Boolean> trashed = nodes.trashAtRevision(caller.companyId(), idOf(item), revisionRead, clock.instant());

    return confirmedOr(trashed, ProblemCondition.PRECONDITION_FAILED);
  }

  // Not redundant: a policy may be lowered, or a folder above trashed, while the restore waits for the row.
  private Mono<RestorePermission> stillRestorable(Caller caller, long itemId) {
    return nodes.restorePermission(caller.companyId(), itemId)
        .filter(restore -> Boolean.TRUE.equals(restore.visible()))
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .flatMap(TrashService::restorableOrRefused);
  }

  private static Mono<RestorePermission> restorableOrRefused(RestorePermission restore) {
    if (Boolean.TRUE.equals(restore.underTrash())) {
      return refused(ProblemCondition.ANCESTOR_TRASHED);
    }

    return grantedOrRefused(restore.canRestore(), restore);
  }

  private Mono<Void> heldLiveFolderOf(Caller caller, Node trashedItem) {
    long folderId = Objects.requireNonNull(trashedItem.parentId());

    return confirmedOr(nodes.holdLiveFolder(caller.companyId(), folderId), ProblemCondition.ANCESTOR_TRASHED);
  }

  private Mono<Void> restored(Caller caller, Node trashedItem) {
    long folderId = Objects.requireNonNull(trashedItem.parentId());
    Mono<Boolean> restored = nodes.restore(caller.companyId(), idOf(trashedItem))
        .onErrorMap(
            DuplicateKeyException.class,
            clash -> new NameTakenException(folderId, trashedItem.name(), clash));

    return confirmedOr(restored, ProblemCondition.ITEM_NOT_FOUND);
  }
}

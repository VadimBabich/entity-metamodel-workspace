package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Nodes.idOf;
import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class ItemWriteService {

  private final NodeRepository nodes;
  private final ItemService items;
  private final WritableFolders writableFolders;
  private final FolderProperties folders;

  ItemWriteService(
      NodeRepository nodes, ItemService items, WritableFolders writableFolders, FolderProperties folders) {
    this.nodes = nodes;
    this.items = items;
    this.writableFolders = writableFolders;
    this.folders = folders;
  }

  @Transactional
  Mono<ReadItem> createFolderIn(Caller caller, long folderId, ItemName name) {
    return writableFolder(caller, folderId)
        .delayUntil(_ -> nodes.holdTreeShapeOf(caller.companyId()))
        .flatMap(_ -> nodes.depthOf(caller.companyId(), folderId))
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .delayUntil(this::aboveTheGreatestDepthOrRefused)
        .delayUntil(_ -> heldLiveFolder(caller, folderId))
        .flatMap(_ -> insertedFolder(caller, folderId, name))
        .delayUntil(_ -> stillWritableFolder(caller, folderId))
        .flatMap(createdFolderId -> items.itemById(caller, createdFolderId));
  }

  @Transactional
  Mono<ReadItem> createTopLevelFolder(Caller caller, ItemName name) {
    return writableFolders.root(caller)
        .flatMap(rootId -> insertedFolder(caller, rootId, name))
        .delayUntil(_ -> stillWritableRoot(caller))
        .flatMap(createdFolderId -> items.itemById(caller, createdFolderId));
  }

  @Transactional
  Mono<ReadItem> rename(Caller caller, long itemId, ItemName name) {
    return writableItem(caller, itemId)
        .flatMap(currentItem -> renamed(caller, currentItem, name))
        .then(Mono.defer(() -> stillWritableItem(caller, itemId)));
  }

  @Transactional
  Mono<ReadItem> renameIfCurrent(Caller caller, long itemId, ItemName name, ItemPrecondition expectation) {
    return writableItem(caller, itemId)
        .filter(expectation::holdsFor)
        .switchIfEmpty(refused(ProblemCondition.PRECONDITION_FAILED))
        .flatMap(currentItem -> renamedAtItsRevision(caller, currentItem, name))
        .then(Mono.defer(() -> stillWritableItem(caller, itemId)));
  }

  @Transactional(readOnly = true)
  Mono<Optional<Long>> visibleItemHolding(Caller caller, long folderId, String name) {
    return nodes.visibleChildNamed(caller.companyId(), folderId, name)
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty());
  }

  private Mono<Void> heldLiveFolder(Caller caller, long folderId) {
    return confirmedOr(nodes.holdLiveFolder(caller.companyId(), folderId), ProblemCondition.ITEM_NOT_FOUND);
  }

  private Mono<Long> insertedFolder(Caller caller, long folderId, ItemName name) {
    Mono<Long> insertedFolderId = nodes.insertFolder(caller.companyId(), folderId, name, caller.sub());

    return NameRefusals.translated(insertedFolderId, folderId, name.text());
  }

  private Mono<VisibleNode> writableFolder(Caller caller, long folderId) {
    return writableFolders.folder(caller, folderId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND));
  }

  private Mono<ReadItem> writableItem(Caller caller, long itemId) {
    return items.itemById(caller, itemId)
        .delayUntil(readItem -> writableOrRefused(readItem.visibleNode()));
  }

  // Not redundant: the write may wait for another transaction, and only a later statement sees a policy lowered
  // meanwhile.
  private Mono<ReadItem> stillWritableItem(Caller caller, long itemId) {
    return writableItem(caller, itemId);
  }

  private Mono<VisibleNode> stillWritableFolder(Caller caller, long folderId) {
    return writableFolder(caller, folderId);
  }

  private Mono<Long> stillWritableRoot(Caller caller) {
    return writableFolders.root(caller);
  }

  private Mono<Void> renamed(Caller caller, ReadItem currentItem, ItemName name) {
    Node item = currentItem.visibleNode().node();
    Mono<Boolean> renamed = nodes.rename(caller.companyId(), idOf(item), name, caller.sub());

    return appliedOr(renamed, ProblemCondition.ITEM_NOT_FOUND, item, name);
  }

  private Mono<Void> renamedAtItsRevision(Caller caller, ReadItem currentItem, ItemName name) {
    Node item = currentItem.visibleNode().node();
    long revisionRead = Objects.requireNonNull(item.revision());
    Mono<Boolean> renamed = nodes.renameAtRevision(caller.companyId(), idOf(item), revisionRead, name, caller.sub());

    return appliedOr(renamed, ProblemCondition.PRECONDITION_FAILED, item, name);
  }

  // No row matched: the item was trashed or changed between the check and the update.
  private static Mono<Void> appliedOr(Mono<Boolean> renamed, ProblemCondition refusal, Node item, ItemName name) {
    long folderId = Objects.requireNonNull(item.parentId());

    Mono<Boolean> renamedUnlessTheNameIsRefused = NameRefusals.translated(renamed, folderId, name.text());

    return confirmedOr(renamedUnlessTheNameIsRefused, refusal);
  }

  private Mono<Void> aboveTheGreatestDepthOrRefused(int folderDepth) {
    int levelsInsideANewFolder = 0;

    if (!folders.admitsFolderIn(folderDepth, levelsInsideANewFolder)) {
      return refused(ProblemCondition.FOLDER_TOO_DEEP);
    }

    return Mono.empty();
  }

  private static Mono<VisibleNode> writableOrRefused(VisibleNode visibleItem) {
    return grantedOrRefused(visibleItem.capabilities().canWrite(), visibleItem);
  }
}

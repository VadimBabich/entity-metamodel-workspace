package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Nodes.idOf;
import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.folders.Destination.AtTopLevel;
import io.github.vadimbabich.workspace.folders.Destination.InFolder;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class ItemMoveService {

  private final NodeRepository nodes;
  private final ItemService items;
  private final WritableFolders writableFolders;
  private final FolderProperties folders;

  ItemMoveService(
      NodeRepository nodes, ItemService items, WritableFolders writableFolders, FolderProperties folders) {
    this.nodes = nodes;
    this.items = items;
    this.writableFolders = writableFolders;
    this.folders = folders;
  }

  // Every lock is taken before the item is judged: once it has moved, its level in the old folder can no longer be
  // read. All writes lock a folder before an item in it, so two of them never deadlock.
  @Transactional
  Mono<ReadItem> move(Caller caller, long itemId, ItemMove move) {
    return items.itemById(caller, itemId)
        .flatMap(ItemMoveService::deletableOrRefused)
        .flatMap(item -> destinationHeldWithTheItem(caller, item, move.destination()))
        .flatMap(folderId -> judgedAndMoved(caller, itemId, folderId, move))
        .then(Mono.defer(() -> stillWritableDestination(caller, move.destination())))
        .then(Mono.defer(() -> stillVisibleItem(caller, itemId)));
  }

  private static Mono<Node> deletableOrRefused(ReadItem readItem) {
    VisibleNode visibleItem = readItem.visibleNode();

    return grantedOrRefused(visibleItem.capabilities().canDelete(), visibleItem.node());
  }

  private Mono<Long> destinationHeldWithTheItem(Caller caller, Node item, Destination destination) {
    return writableDestination(caller, destination)
        .delayUntil(_ -> heldAgainstOtherFolderMoves(item))
        .delayUntil(folderId -> heldLiveFolder(caller, folderId))
        .delayUntil(_ -> heldLiveItem(caller, idOf(item)));
  }

  private Mono<Long> writableDestination(Caller caller, Destination destination) {
    return switch (destination) {
      case AtTopLevel _ -> writableFolders.root(caller);
      case InFolder(long folderId) -> writableFolders.folder(caller, folderId)
          .map(writableFolder -> idOf(writableFolder.node()))
          .switchIfEmpty(refusedDestination());
    };
  }

  // Not redundant: the move may wait for another transaction, and only a later statement sees a policy lowered
  // meanwhile.
  private Mono<Long> stillWritableDestination(Caller caller, Destination destination) {
    return writableDestination(caller, destination);
  }

  // Two crossing moves lock different rows, so only a lock of the whole company keeps them from closing a circle.
  private Mono<Void> heldAgainstOtherFolderMoves(Node item) {
    if (!item.isFolder()) {
      return Mono.empty();
    }

    return nodes.holdFolderMovesOf(item.companyId());
  }

  private Mono<Boolean> heldLiveFolder(Caller caller, long folderId) {
    return nodes.holdLiveFolder(caller.companyId(), folderId)
        .filter(Boolean::booleanValue)
        .switchIfEmpty(refusedDestination());
  }

  private Mono<Void> heldLiveItem(Caller caller, long itemId) {
    return confirmedOr(nodes.holdLiveItem(caller.companyId(), itemId), ProblemCondition.ITEM_NOT_FOUND);
  }

  private Mono<Void> judgedAndMoved(Caller caller, long itemId, long folderId, ItemMove move) {
    return items.itemById(caller, itemId)
        .delayUntil(_ -> movableOrRefused(caller, itemId))
        .filter(move.expectation()::holdsFor)
        .switchIfEmpty(refused(ProblemCondition.PRECONDITION_FAILED))
        .map(currentItem -> currentItem.visibleNode().node())
        .delayUntil(item -> suitableOrRefused(item, folderId, move.destination()))
        .flatMap(item -> moved(caller, item, folderId, move));
  }

  private Mono<Void> movableOrRefused(Caller caller, long itemId) {
    return confirmedOr(nodes.isMovableItem(caller.companyId(), itemId), ProblemCondition.PERMISSION_DENIED);
  }

  private Mono<Void> suitableOrRefused(Node item, long folderId, Destination destination) {
    if (item.isFolder()) {
      return outsideTheFolderOrRefused(item, folderId)
          .then(Mono.defer(() -> aboveTheGreatestDepthOrRefused(item, folderId)));
    }

    if (destination instanceof AtTopLevel) {
      return refused(ProblemCondition.FILE_AT_TOP_LEVEL);
    }

    return Mono.empty();
  }

  private Mono<Void> outsideTheFolderOrRefused(Node movedFolder, long folderId) {
    Mono<Boolean> liesOutside = nodes.liesWithin(movedFolder.companyId(), folderId, idOf(movedFolder))
        .map(liesWithin -> !liesWithin);

    return confirmedOr(liesOutside, ProblemCondition.FOLDER_INTO_ITSELF);
  }

  private Mono<Void> aboveTheGreatestDepthOrRefused(Node movedFolder, long folderId) {
    Mono<Integer> destinationDepth = nodes.depthOf(movedFolder.companyId(), folderId);
    Mono<Integer> levelsInside = nodes.heightOf(movedFolder.companyId(), idOf(movedFolder));

    Mono<Boolean> depthIsAdmitted = destinationDepth
        .zipWhen(_ -> levelsInside, folders::admitsFolderIn);

    return confirmedOr(depthIsAdmitted, ProblemCondition.FOLDER_TOO_DEEP);
  }

  private Mono<Void> moved(Caller caller, Node item, long folderId, ItemMove move) {
    String resultingName = move.newName().map(ItemName::text).orElse(item.name());

    Mono<Void> moved = nodes.move(item.companyId(), idOf(item), folderId, resultingName, caller.sub());

    return NameRefusals.translated(moved, folderId, resultingName);
  }

  // A folder's owner may reach an item its own policy hides from them; after a move elsewhere they may not.
  private Mono<ReadItem> stillVisibleItem(Caller caller, long itemId) {
    return confirmedOr(nodes.isVisibleItem(caller.companyId(), itemId), ProblemCondition.PERMISSION_DENIED)
        .then(Mono.defer(() -> items.itemById(caller, itemId)));
  }

  private static <T> Mono<T> refusedDestination() {
    return Mono.error(NewFolderReference::missing);
  }
}

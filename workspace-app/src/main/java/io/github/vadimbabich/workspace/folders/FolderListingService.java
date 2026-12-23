package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.missingRoot;

import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SharedWithTheCaller;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.folders.ListingScope.TrashOfTheCaller;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class FolderListingService {

  private final NodeRepository nodes;
  private final ListingCursors cursors;
  private final ListingOrderMeter orderMeter;

  FolderListingService(NodeRepository nodes, ListingCursors cursors, ListingOrderMeter orderMeter) {
    this.nodes = nodes;
    this.cursors = cursors;
    this.orderMeter = orderMeter;
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> topLevelFolders(
      Caller caller, ListingOrder order, ListingFilters filters, int limit, @Nullable String cursor) {
    ListingQuery topLevel = ListingQuery.of(caller, new TopLevel(), order, filters);

    return pageUnderTheRoot(topLevel, cursor, limit);
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> sharedItems(Caller caller, int limit, @Nullable String cursor) {
    return unfilteredPage(caller, new SharedWithTheCaller(), cursor, limit);
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> trash(Caller caller, int limit, @Nullable String cursor) {
    return unfilteredPage(caller, new TrashOfTheCaller(), cursor, limit);
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> children(
      Caller caller, long folderId, ListingOrder order, ListingFilters filters, int limit, @Nullable String cursor) {
    ListingQuery children = ListingQuery.of(caller, new ChildrenOf(folderId), order, filters);

    return pageInListableFolder(children, folderId, cursor, limit);
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> descendants(
      Caller caller, long folderId, ListingOrder order, ListingFilters filters, int limit, @Nullable String cursor) {
    ListingQuery subtree = ListingQuery.of(caller, new SubtreeOf(folderId), order, filters);

    return pageInListableFolder(subtree, folderId, cursor, limit);
  }

  private Mono<VisibleNodePage> unfilteredPage(
      Caller caller, ListingScope scope, @Nullable String cursor, int limit) {
    ListingQuery unfilteredByName = ListingQuery.of(caller, scope, ListingOrder.NAME_ASCENDING, ListingFilters.NONE);

    return pageUnderTheRoot(unfilteredByName, cursor, limit);
  }

  private Mono<VisibleNodePage> pageUnderTheRoot(ListingQuery query, @Nullable String cursor, int limit) {
    return nodes.rootOf(query.companyId())
        .switchIfEmpty(missingRoot())
        .flatMap(rootId -> visiblePage(query, rootId, cursor, limit));
  }

  private Mono<VisibleNodePage> pageInListableFolder(
      ListingQuery query, long folderId, @Nullable String cursor, int limit) {
    Mono<Void> folderIsListable = confirmedOr(
        nodes.isListableFolder(query.companyId(), folderId), ProblemCondition.ITEM_NOT_FOUND);

    return folderIsListable.then(Mono.defer(() -> visiblePage(query, folderId, cursor, limit)));
  }

  private Mono<VisibleNodePage> visiblePage(ListingQuery query, long folderId, @Nullable String cursor, int limit) {
    ListedFolder folder = new ListedFolder(query.companyId(), folderId, query.scope(), query.filters());

    return pageOfNodes(query, folder, cursor, limit)
        .doOnNext(_ -> orderMeter.countListingIn(query.order()))
        .map(page -> visibleNodePageOf(query, page));
  }

  private Mono<Slice<VisibleNode>> pageOfNodes(
      ListingQuery query, ListedFolder folder, @Nullable String cursor, int limit) {
    if (cursor == null) {
      return nodes.firstPageIn(folder, query.order(), limit);
    }

    return Mono.fromCallable(() -> cursors.anchorOf(query, cursor))
        .flatMap(anchorId -> pageAfterVisibleAnchor(folder, query.order(), anchorId, limit));
  }

  private Mono<Slice<VisibleNode>> pageAfterVisibleAnchor(
      ListedFolder folder, ListingOrder order, long anchorId, int limit) {
    Mono<Void> anchorIsVisible = confirmedOr(anchorIsStillVisible(folder, anchorId), ProblemCondition.INVALID_CURSOR);

    return anchorIsVisible.then(Mono.defer(() -> nodes.pageAfter(folder, order, anchorId, limit)));
  }

  // Checked by id: looking for the anchor in the list would compute the list again for every page. The cursor is
  // already bound to the caller and the query.
  private Mono<Boolean> anchorIsStillVisible(ListedFolder folder, long anchorId) {
    return switch (folder.scope()) {
      case TopLevel _, ChildrenOf _ -> nodes.isVisibleChildIn(folder, anchorId);
      case SubtreeOf _, SharedWithTheCaller _ -> nodes.isVisibleItem(folder.companyId(), anchorId);
      case TrashOfTheCaller _ -> nodes.isRestorableItem(folder.companyId(), anchorId);
    };
  }

  private VisibleNodePage visibleNodePageOf(ListingQuery query, Slice<VisibleNode> page) {
    Optional<String> nextCursor = nextCursorOf(query, page);

    return new VisibleNodePage(page.getContent(), nextCursor, query.scope());
  }

  private Optional<String> nextCursorOf(ListingQuery query, Slice<VisibleNode> page) {
    if (!page.hasNext()) {
      return Optional.empty();
    }

    VisibleNode lastNode = page.getContent().getLast();
    String nextCursor = cursors.cursorAfter(query, Nodes.idOf(lastNode.node()));

    return Optional.of(nextCursor);
  }
}

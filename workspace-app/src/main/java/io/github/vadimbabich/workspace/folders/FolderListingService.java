package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.Objects;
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

  FolderListingService(NodeRepository nodes, ListingCursors cursors) {
    this.nodes = nodes;
    this.cursors = cursors;
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> topLevelFolders(Caller caller, int limit, @Nullable String cursor) {
    ListingQuery topLevel = ListingQuery.of(caller, new TopLevel());

    return nodes.rootOf(caller.companyId())
        .switchIfEmpty(Mono.error(() -> new IllegalStateException("the caller's company has no root folder")))
        .flatMap(rootId -> visiblePage(topLevel, rootId, cursor, limit));
  }

  @Transactional(readOnly = true)
  Mono<VisibleNodePage> children(Caller caller, long folderId, int limit, @Nullable String cursor) {
    ListingQuery children = ListingQuery.of(caller, new ChildrenOf(folderId));

    return nodes.isListableFolder(caller.companyId(), folderId)
        .filter(Boolean::booleanValue)
        .switchIfEmpty(Mono.error(() -> new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND)))
        .flatMap(_ -> visiblePage(children, folderId, cursor, limit));
  }

  private Mono<VisibleNodePage> visiblePage(ListingQuery query, long folderId, @Nullable String cursor, int limit) {
    ListedFolder folder = new ListedFolder(query.companyId(), folderId, query.scope());
    Optional<Long> parentIdShown = parentIdShownFor(query.scope());

    return pageOfNodes(query, folder, cursor, limit)
        .map(page -> new VisibleNodePage(page.getContent(), nextCursorOf(query, page), parentIdShown));
  }

  private static Optional<Long> parentIdShownFor(ListingScope scope) {
    return switch (scope) {
      case TopLevel _ -> Optional.empty();
      case ChildrenOf(long folderId) -> Optional.of(folderId);
    };
  }

  private Mono<Slice<VisibleNode>> pageOfNodes(
      ListingQuery query, ListedFolder folder, @Nullable String cursor, int limit) {
    if (cursor == null) {
      return nodes.firstPageIn(folder, limit);
    }

    return Mono.fromCallable(() -> cursors.anchorOf(query, cursor))
        .flatMap(anchorId -> pageAfterListedAnchor(folder, anchorId, limit));
  }

  private Mono<Slice<VisibleNode>> pageAfterListedAnchor(ListedFolder folder, long anchorId, int limit) {
    return nodes.isListedIn(folder, anchorId)
        .filter(Boolean::booleanValue)
        .switchIfEmpty(Mono.error(() -> new ProblemConditionException(ProblemCondition.INVALID_CURSOR)))
        .flatMap(_ -> nodes.pageAfter(folder, anchorId, limit));
  }

  private Optional<String> nextCursorOf(ListingQuery query, Slice<VisibleNode> page) {
    if (!page.hasNext()) {
      return Optional.empty();
    }

    VisibleNode lastNode = page.getContent().getLast();
    String nextCursor = cursors.cursorAfter(query, Objects.requireNonNull(lastNode.node().id()));

    return Optional.of(nextCursor);
  }
}

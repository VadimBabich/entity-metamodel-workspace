package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.FoldersApi;
import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.Capabilities;
import io.github.vadimbabich.workspace.contract.model.FolderTree;
import io.github.vadimbabich.workspace.contract.model.ListingSortKey;
import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.contract.model.TreeFolder;
import io.github.vadimbabich.workspace.domain.CallerCapabilities;
import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class FoldersController implements FoldersApi {

  private final FolderListingService listing;
  private final FolderTreeService trees;
  private final SubtreeReadLimits subtreeReads;

  FoldersController(FolderListingService listing, FolderTreeService trees, SubtreeReadLimits subtreeReads) {
    this.listing = listing;
    this.trees = trees;
    this.subtreeReads = subtreeReads;
  }

  @InitBinder("metadata")
  void bindEachMetadataPairWhole(WebDataBinder binder) {
    binder.registerCustomEditor(List.class, new WholeQueryValues());
  }

  @Override
  public Mono<NodePage> listTopLevelFolders(
      @Nullable List<@Nullable ListingSortKey> sort, @Nullable String q,
      @Nullable Long sizeGte, @Nullable Long sizeLte,
      @Nullable OffsetDateTime createdFrom, @Nullable OffsetDateTime createdBefore,
      @Nullable OffsetDateTime modifiedFrom, @Nullable OffsetDateTime modifiedBefore,
      @Nullable List<@Nullable MediaKind> mediaKind, @Nullable List<@Nullable String> contentType,
      @Nullable String contentTypePrefix, @Nullable List<@Nullable String> metadata,
      Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    ListingOrder order = RequestedOrders.orderOf(sort, q);
    ListingFilters filters = new RequestedFilters(
        q, sizeGte, sizeLte, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKind, contentType,
        contentTypePrefix, metadata)
        .toListingFilters();

    return Caller.current()
        .flatMap(caller -> listing.topLevelFolders(caller, order, filters, limit, cursor))
        .map(FoldersController::pageOf);
  }

  @Override
  public Mono<NodePage> listFolderChildren(
      String folderId,
      @Nullable List<@Nullable ListingSortKey> sort, @Nullable String q,
      @Nullable Long sizeGte, @Nullable Long sizeLte,
      @Nullable OffsetDateTime createdFrom, @Nullable OffsetDateTime createdBefore,
      @Nullable OffsetDateTime modifiedFrom, @Nullable OffsetDateTime modifiedBefore,
      @Nullable List<@Nullable MediaKind> mediaKind, @Nullable List<@Nullable String> contentType,
      @Nullable String contentTypePrefix, @Nullable List<@Nullable String> metadata,
      Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);
    ListingOrder order = RequestedOrders.orderOf(sort, q);
    ListingFilters filters = new RequestedFilters(
        q, sizeGte, sizeLte, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKind, contentType,
        contentTypePrefix, metadata)
        .toListingFilters();

    return Caller.current()
        .flatMap(caller -> listing.children(caller, storedFolderId, order, filters, limit, cursor))
        .map(FoldersController::pageOf);
  }

  @Override
  public Mono<NodePage> listFolderDescendants(
      String folderId,
      @Nullable List<@Nullable ListingSortKey> sort, @Nullable String q,
      @Nullable Long sizeGte, @Nullable Long sizeLte,
      @Nullable OffsetDateTime createdFrom, @Nullable OffsetDateTime createdBefore,
      @Nullable OffsetDateTime modifiedFrom, @Nullable OffsetDateTime modifiedBefore,
      @Nullable List<@Nullable MediaKind> mediaKind, @Nullable List<@Nullable String> contentType,
      @Nullable String contentTypePrefix, @Nullable List<@Nullable String> metadata,
      Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);
    ListingOrder order = RequestedOrders.orderOf(sort, q);
    ListingFilters filters = new RequestedFilters(
        q, sizeGte, sizeLte, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKind, contentType,
        contentTypePrefix, metadata)
        .toListingFilters();

    return Caller.current()
        .flatMap(caller -> admittedDescendants(caller, storedFolderId, order, filters, limit, cursor))
        .map(FoldersController::pageOf);
  }

  @Override
  public Mono<FolderTree> getFolderTree(String folderId, Integer depth, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);

    return Caller.current()
        .flatMap(caller -> trees.treeBelow(caller, storedFolderId, depth))
        .map(FoldersController::treeOf);
  }

  private Mono<VisibleNodePage> admittedDescendants(
      Caller caller, long folderId, ListingOrder order, ListingFilters filters, int limit, @Nullable String cursor) {
    Mono<VisibleNodePage> subtreePage = listing.descendants(caller, folderId, order, filters, limit, cursor);

    return subtreeReads.admitted(caller.appUserId(), subtreePage);
  }

  private static NodePage pageOf(VisibleNodePage visiblePage) {
    List<Node> items = new ArrayList<>();

    for (VisibleNode visibleNode : visiblePage.nodes()) {
      Node item = toContract(visibleNode);
      Optional<Long> shownParentId = parentIdShownIn(visiblePage.scope(), visibleNode);

      shownParentId.map(WireIdentifiers::wireFormOf).ifPresent(item::parentId);

      items.add(item);
    }

    NodePage page = new NodePage(items);
    visiblePage.nextCursor().ifPresent(page::nextCursor);

    return page;
  }

  // The top level's parent is the company's root, whose id is not part of the API, so it shows none.
  private static Optional<Long> parentIdShownIn(ListingScope scope, VisibleNode visibleNode) {
    return switch (scope) {
      case TopLevel _ -> Optional.empty();
      case ChildrenOf _, SubtreeOf _ -> Optional.ofNullable(visibleNode.node().parentId());
    };
  }

  private static Node toContract(VisibleNode visibleNode) {
    io.github.vadimbabich.workspace.domain.Node node = visibleNode.node();
    NodeKind kind = kindOf(node);
    Capabilities capabilities = capabilitiesOf(visibleNode.capabilities());
    OffsetDateTime createdAt = utcOf(node.createdAt());
    OffsetDateTime modifiedAt = utcOf(node.modifiedAt());
    Actor creator = actorOf(node.createdBy(), visibleNode.creator());
    Actor modifier = actorOf(node.modifiedBy(), visibleNode.modifier());
    Map<String, String> metadataShown = metadataShownTo(visibleNode);
    String itemId = WireIdentifiers.wireFormOf(Objects.requireNonNull(node.id()));

    Node item = new Node(
        itemId, kind, node.name(), createdAt, creator, modifiedAt, modifier, metadataShown, capabilities);

    item.contentType(node.contentType());
    StoredMediaKinds.kindOf(node.mediaKind()).ifPresent(item::mediaKind);

    if (!node.isFolder()) {
      item.sizeBytes(node.sizeBytes());
    }

    return item;
  }

  private static NodeKind kindOf(io.github.vadimbabich.workspace.domain.Node node) {
    if (node.isFolder()) {
      return NodeKind.FOLDER;
    }

    return NodeKind.FILE;
  }

  private static Capabilities capabilitiesOf(CallerCapabilities granted) {
    return new Capabilities(
        granted.canList(), granted.canRead(), granted.canWrite(), granted.canDelete(), granted.canAssign());
  }

  private static OffsetDateTime utcOf(@Nullable Instant instant) {
    return Objects.requireNonNull(instant).atOffset(ZoneOffset.UTC);
  }

  private static Actor actorOf(@Nullable String subject, Optional<ActorName> knownUser) {
    Actor actor = new Actor(Objects.requireNonNull(subject));

    knownUser.map(ActorName::getDisplayName).ifPresent(actor::displayName);

    return actor;
  }

  private static Map<String, String> metadataShownTo(VisibleNode visibleNode) {
    if (!visibleNode.capabilities().canRead()) {
      return Map.of();
    }

    return visibleNode.node().userMetadata().pairs();
  }

  private static FolderTree treeOf(BoundedTree boundedTree) {
    List<TreeFolder> folders = new ArrayList<>();

    for (BoundedTree.Entry entry : boundedTree.entries()) {
      BranchFolder folder = entry.folder();
      String folderId = WireIdentifiers.wireFormOf(folder.id());
      String parentId = WireIdentifiers.wireFormOf(folder.parentId());

      folders.add(new TreeFolder(folderId, parentId, folder.name(), entry.depth(), folder.hasSubfolders()));
    }

    return new FolderTree(folders, boundedTree.truncated());
  }
}

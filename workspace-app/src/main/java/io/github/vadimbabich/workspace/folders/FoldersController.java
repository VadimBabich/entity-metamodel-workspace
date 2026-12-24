package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.FoldersApi;
import io.github.vadimbabich.workspace.contract.model.FolderTree;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ListingSortKey;
import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.contract.model.NewFolder;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.contract.model.TreeFolder;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.beans.PropertyEditorSupport;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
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
  private final ItemWrites writes;
  private final ItemRepresentations representations;

  FoldersController(
      FolderListingService listing, FolderTreeService trees, SubtreeReadLimits subtreeReads,
      ItemWrites writes, ItemRepresentations representations) {
    this.listing = listing;
    this.trees = trees;
    this.subtreeReads = subtreeReads;
    this.writes = writes;
    this.representations = representations;
  }

  @InitBinder({"metadata", "tag", "tagAny"})
  void bindEachValueWhole(WebDataBinder binder) {
    binder.registerCustomEditor(List.class, new WholeQueryValues());
  }

  @Override
  public Mono<NodePage> listTopLevelFolders(
      @Nullable List<@Nullable ListingSortKey> sort, @Nullable String q,
      @Nullable Long sizeGte, @Nullable Long sizeLte,
      @Nullable OffsetDateTime createdFrom, @Nullable OffsetDateTime createdBefore,
      @Nullable OffsetDateTime modifiedFrom, @Nullable OffsetDateTime modifiedBefore,
      @Nullable List<@Nullable MediaKind> mediaKind, @Nullable List<@Nullable String> contentType,
      @Nullable List<@Nullable String> contentTypePrefix, @Nullable List<@Nullable String> metadata,
      @Nullable Boolean hasThumbnail, @Nullable List<@Nullable String> tag, @Nullable List<@Nullable String> tagAny,
      @Nullable Boolean untagged, Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    ListingOrder order = RequestedOrders.orderOf(sort, q);
    ListingFilters filters = new RequestedFilters(
        q, sizeGte, sizeLte, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKind, contentType,
        contentTypePrefix, metadata, hasThumbnail, tag, tagAny, untagged)
        .toListingFilters();

    return Caller.current()
        .flatMap(caller -> listing.topLevelFolders(caller, order, filters, limit, cursor))
        .map(NodePages::pageOf);
  }

  @Override
  public Mono<NodePage> listFolderChildren(
      String folderId,
      @Nullable List<@Nullable ListingSortKey> sort, @Nullable String q,
      @Nullable Long sizeGte, @Nullable Long sizeLte,
      @Nullable OffsetDateTime createdFrom, @Nullable OffsetDateTime createdBefore,
      @Nullable OffsetDateTime modifiedFrom, @Nullable OffsetDateTime modifiedBefore,
      @Nullable List<@Nullable MediaKind> mediaKind, @Nullable List<@Nullable String> contentType,
      @Nullable List<@Nullable String> contentTypePrefix, @Nullable List<@Nullable String> metadata,
      @Nullable Boolean hasThumbnail, @Nullable List<@Nullable String> tag, @Nullable List<@Nullable String> tagAny,
      @Nullable Boolean untagged, Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);
    ListingOrder order = RequestedOrders.orderOf(sort, q);
    ListingFilters filters = new RequestedFilters(
        q, sizeGte, sizeLte, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKind, contentType,
        contentTypePrefix, metadata, hasThumbnail, tag, tagAny, untagged)
        .toListingFilters();

    return Caller.current()
        .flatMap(caller -> listing.children(caller, storedFolderId, order, filters, limit, cursor))
        .map(NodePages::pageOf);
  }

  @Override
  public Mono<NodePage> listFolderDescendants(
      String folderId,
      @Nullable List<@Nullable ListingSortKey> sort, @Nullable String q,
      @Nullable Long sizeGte, @Nullable Long sizeLte,
      @Nullable OffsetDateTime createdFrom, @Nullable OffsetDateTime createdBefore,
      @Nullable OffsetDateTime modifiedFrom, @Nullable OffsetDateTime modifiedBefore,
      @Nullable List<@Nullable MediaKind> mediaKind, @Nullable List<@Nullable String> contentType,
      @Nullable List<@Nullable String> contentTypePrefix, @Nullable List<@Nullable String> metadata,
      @Nullable Boolean hasThumbnail, @Nullable List<@Nullable String> tag, @Nullable List<@Nullable String> tagAny,
      @Nullable Boolean untagged, Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);
    ListingOrder order = RequestedOrders.orderOf(sort, q);
    ListingFilters filters = new RequestedFilters(
        q, sizeGte, sizeLte, createdFrom, createdBefore, modifiedFrom, modifiedBefore, mediaKind, contentType,
        contentTypePrefix, metadata, hasThumbnail, tag, tagAny, untagged)
        .toListingFilters();

    return Caller.current()
        .flatMap(caller -> admittedDescendants(caller, storedFolderId, order, filters, limit, cursor))
        .map(NodePages::pageOf);
  }

  @Override
  public Mono<FolderTree> getFolderTree(String folderId, Integer depth, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);

    return Caller.current()
        .flatMap(caller -> trees.treeBelow(caller, storedFolderId, depth))
        .map(FoldersController::treeOf);
  }

  @Override
  public Mono<Item> createTopLevelFolder(Mono<NewFolder> newFolder, ServerWebExchange exchange) {
    Mono<ItemName> requestedName = newFolder.map(folder -> new ItemName(folder.getName()));

    return Caller.current()
        .zipWith(requestedName, writes::createTopLevelFolder)
        .flatMap(creation -> creation)
        .map(createdFolder -> representations.created(createdFolder, exchange));
  }

  @Override
  public Mono<Item> createFolder(String folderId, Mono<NewFolder> newFolder, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);
    Mono<ItemName> requestedName = newFolder.map(folder -> new ItemName(folder.getName()));

    return Caller.current()
        .zipWith(requestedName, (caller, name) -> writes.createFolderIn(caller, storedFolderId, name))
        .flatMap(creation -> creation)
        .map(createdFolder -> representations.created(createdFolder, exchange));
  }

  private Mono<VisibleNodePage> admittedDescendants(
      Caller caller, long folderId, ListingOrder order, ListingFilters filters, int limit, @Nullable String cursor) {
    Mono<VisibleNodePage> subtreePage = listing.descendants(caller, folderId, order, filters, limit, cursor);

    return subtreeReads.admitted(caller.appUserId(), subtreePage);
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

  // Spring splits a lone query value on commas when it binds a list; a metadata value or a tag's name may hold one.
  private static final class WholeQueryValues extends PropertyEditorSupport {

    @Override
    public void setAsText(String queryValue) {
      setValue(List.of(queryValue));
    }
  }
}

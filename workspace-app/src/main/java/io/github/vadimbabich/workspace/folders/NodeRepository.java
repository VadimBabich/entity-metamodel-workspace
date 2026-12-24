package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.PropertyRef;
import io.github.vadimbabich.entitymetamodel.runtime.SortOrder;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.config.CompanyLocks;
import io.github.vadimbabich.workspace.config.RowLocks;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import io.github.vadimbabich.workspace.domain.CallerCapabilities;
import io.github.vadimbabich.workspace.domain.CompanyTrashAge;
import io.github.vadimbabich.workspace.domain.CompanyTrashAge__;
import io.github.vadimbabich.workspace.domain.CurrentRendition;
import io.github.vadimbabich.workspace.domain.CurrentRendition__;
import io.github.vadimbabich.workspace.domain.FolderBranch;
import io.github.vadimbabich.workspace.domain.FolderBranch__;
import io.github.vadimbabich.workspace.domain.FolderHeight;
import io.github.vadimbabich.workspace.domain.FolderHeight__;
import io.github.vadimbabich.workspace.domain.HandOverPermission;
import io.github.vadimbabich.workspace.domain.HandOverPermission__;
import io.github.vadimbabich.workspace.domain.MovePermission;
import io.github.vadimbabich.workspace.domain.MovePermission__;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.NodeDepth;
import io.github.vadimbabich.workspace.domain.NodeDepth__;
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.domain.PurgeableItem__;
import io.github.vadimbabich.workspace.domain.RemovalPermission;
import io.github.vadimbabich.workspace.domain.RemovalPermission__;
import io.github.vadimbabich.workspace.domain.Rendition;
import io.github.vadimbabich.workspace.domain.RestorePermission;
import io.github.vadimbabich.workspace.domain.RestorePermission__;
import io.github.vadimbabich.workspace.domain.RootPermission;
import io.github.vadimbabich.workspace.domain.RootPermission__;
import io.github.vadimbabich.workspace.domain.SharedPermission__;
import io.github.vadimbabich.workspace.domain.SubtreePermission__;
import io.github.vadimbabich.workspace.domain.TrashPermission__;
import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SharedWithTheCaller;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.folders.ListingScope.TrashOfTheCaller;
import io.github.vadimbabich.workspace.query.ListingFilterConditions;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingKeyset;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.query.NameFold;
import io.github.vadimbabich.workspace.query.PermissionConditions;
import io.github.vadimbabich.workspace.query.TreeMembership;
import io.github.vadimbabich.workspace.store.StoredContent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.relational.core.query.Update;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface NodeRepository extends Repository<Node, Long>, NodeQueries, NodeUpdates {
}

interface NodeQueries {

  Mono<Long> rootOf(long companyId);

  Mono<RootPermission> rootPermission(long companyId);

  Mono<Integer> depthOf(long companyId, long nodeId);

  Mono<Integer> heightOf(long companyId, long folderId);

  Mono<Boolean> liesWithin(long companyId, long nodeId, long folderId);

  Mono<Boolean> isListableFolder(long companyId, long folderId);

  Mono<Slice<VisibleNode>> firstPageIn(ListedFolder folder, ListingOrder order, int limit);

  Mono<Slice<VisibleNode>> pageAfter(ListedFolder folder, ListingOrder order, long anchorId, int limit);

  Mono<Boolean> isVisibleChildIn(ListedFolder folder, long nodeId);

  Mono<Boolean> isVisibleItem(long companyId, long nodeId);

  Mono<VisibleNode> visibleItem(long companyId, long nodeId);

  Mono<Long> visibleChildNamed(long companyId, long folderId, String name);

  Mono<RemovalPermission> removalPermission(long companyId, long nodeId);

  Mono<Boolean> isMovableItem(long companyId, long nodeId);

  Mono<Boolean> mayBeHandedOver(long companyId, long nodeId);

  Mono<TrashedItem> trashedItem(long companyId, long nodeId);

  Mono<RestorePermission> restorePermission(long companyId, long nodeId);

  Mono<Boolean> isRestorableItem(long companyId, long nodeId);

  Mono<PurgeableItem> purgeableItem(long companyId, long nodeId);

  Mono<List<PurgeableItem>> longestTrashedIn(long companyId, Instant trashedBefore, int limit);

  Mono<List<Long>> companiesHoldingTrashOlderThan(Instant trashedBefore);

  Mono<List<BranchFolder>> listableFoldersBelow(long companyId, long folderId, int depth, int foldersSought);
}

@Component
class NodeQueriesImpl implements NodeQueries {

  private static final Logger LOG = LoggerFactory.getLogger(NodeQueriesImpl.class);
  private static final EntityRef<AppUser> CREATOR = AppUser__.ENTITY.as("creator");
  private static final EntityRef<AppUser> MODIFIER = AppUser__.ENTITY.as("modifier");
  private static final EntityRef<CurrentRendition> THUMBNAIL = CurrentRendition__.ENTITY.as("thumbnail");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;
  private final ListingKeyset listingKeyset;

  NodeQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer, ListingKeyset listingKeyset) {
    this.executor = executor;
    this.renderer = renderer;
    this.listingKeyset = listingKeyset;
  }

  @Override
  public Mono<Long> rootOf(long companyId) {
    FluentSelect<Node> root = FluentSelect.from(Node__.ENTITY)
        .where(Node__.COMPANY_ID.is(companyId).and(Node__.PARENT_ID.isNull()));

    LOG.atDebug()
        .addKeyValue("queryName", "rootOf")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(root).preview())
        .log("query");

    return executor.one(root)
        .map(Nodes::idOf);
  }

  @Override
  public Mono<RootPermission> rootPermission(long companyId) {
    FluentSelect<RootPermission> permissionOnTheRoot = FluentSelect.from(RootPermission__.ENTITY)
        .where(RootPermission__.COMPANY_ID.is(companyId));

    LOG.atDebug()
        .addKeyValue("queryName", "rootPermission")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(permissionOnTheRoot).preview())
        .log("query");

    return executor.one(permissionOnTheRoot);
  }

  @Override
  public Mono<Integer> depthOf(long companyId, long nodeId) {
    FluentSelect<NodeDepth> depthOfTheItem = FluentSelect.from(NodeDepth__.ENTITY)
        .where(NodeDepth__.COMPANY_ID.is(companyId).and(NodeDepth__.NODE_ID.is(nodeId)));

    LOG.atDebug()
        .addKeyValue("queryName", "depthOf")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(depthOfTheItem).preview())
        .log("query");

    return executor.one(depthOfTheItem)
        .map(NodeDepth::depth);
  }

  @Override
  public Mono<Integer> heightOf(long companyId, long folderId) {
    FluentSelect<FolderHeight> heightOfTheFolder = FluentSelect.from(FolderHeight__.ENTITY)
        .where(FolderHeight__.COMPANY_ID.is(companyId).and(FolderHeight__.NODE_ID.is(folderId)));

    LOG.atDebug()
        .addKeyValue("queryName", "heightOf")
        .addKeyValue("folderId", folderId)
        .addKeyValue("sqlPreview", () -> renderer.render(heightOfTheFolder).preview())
        .log("query");

    return executor.one(heightOfTheFolder)
        .map(FolderHeight::height);
  }

  @Override
  public Mono<Boolean> liesWithin(long companyId, long nodeId, long folderId) {
    Condition theItem = Node__.COMPANY_ID.is(companyId)
        .and(Node__.ID.is(nodeId));
    FluentSelect<Node> itemWithinTheFolder = FluentSelect.from(Node__.ENTITY)
        .where(theItem.and(TreeMembership.liesWithin(folderId)));

    LOG.atDebug()
        .addKeyValue("queryName", "liesWithin")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("folderId", folderId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(itemWithinTheFolder).preview())
        .log("query");

    return executor.exists(itemWithinTheFolder);
  }

  @Override
  public Mono<Boolean> isListableFolder(long companyId, long folderId) {
    Condition liveFolder = liveIn(companyId)
        .and(Node__.ID.is(folderId))
        .and(Node__.KIND_RANK.is(Node.FOLDER));
    FluentSelect<Node> listableFolder = withPermissions()
        .where(liveFolder.and(NodePermission__.CAN_LIST.is(true)));

    LOG.atDebug()
        .addKeyValue("queryName", "isListableFolder")
        .addKeyValue("folderId", folderId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(listableFolder).preview())
        .log("query");

    return executor.exists(listableFolder);
  }

  @Override
  public Mono<Slice<VisibleNode>> firstPageIn(ListedFolder folder, ListingOrder order, int limit) {
    return pageOf("firstPageIn", folder, order, visibleIn(folder), limit);
  }

  @Override
  public Mono<Slice<VisibleNode>> pageAfter(ListedFolder folder, ListingOrder order, long anchorId, int limit) {
    FluentSelect<Node> visibleAfterTheAnchor = visibleIn(folder)
        .where(listingKeyset.after(order, anchorId, folder.filters().searchText()));

    return pageOf("pageAfter", folder, order, visibleAfterTheAnchor, limit);
  }

  @Override
  public Mono<Boolean> isVisibleChildIn(ListedFolder folder, long nodeId) {
    FluentSelect<Node> visibleChild = visibleChildrenIn(folder)
        .where(Node__.ID.is(nodeId));

    LOG.atDebug()
        .addKeyValue("queryName", "isVisibleChildIn")
        .addKeyValue("scope", folder.scope())
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(visibleChild).preview())
        .log("query");

    return executor.exists(visibleChild);
  }

  @Override
  public Mono<Boolean> isVisibleItem(long companyId, long nodeId) {
    FluentSelect<Node> visibleItem = withPermissions()
        .where(visibleLiveItem(companyId, nodeId));

    LOG.atDebug()
        .addKeyValue("queryName", "isVisibleItem")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(visibleItem).preview())
        .log("query");

    return executor.exists(visibleItem);
  }

  @Override
  public Mono<VisibleNode> visibleItem(long companyId, long nodeId) {
    FluentSelect<Node> visibleItem = withThumbnail(withActorNames(withPermissions()))
        .where(visibleLiveItem(companyId, nodeId));

    LOG.atDebug()
        .addKeyValue("queryName", "visibleItem")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(visibleItem).preview())
        .log("query");

    return executor.one(visibleItem, NodeQueriesImpl::visibleItemOf);
  }

  @Override
  public Mono<Long> visibleChildNamed(long companyId, long folderId, String name) {
    FluentSelect<Node> visibleChild = withPermissions()
        .where(visibleLiveChildOf(companyId, folderId).and(NameFold.isTheSameNameAs(name)));

    LOG.atDebug()
        .addKeyValue("queryName", "visibleChildNamed")
        .addKeyValue("folderId", folderId)
        .addKeyValue("sqlPreview", () -> renderer.render(visibleChild).preview())
        .log("query");

    return executor.one(visibleChild)
        .map(Nodes::idOf);
  }

  @Override
  public Mono<RemovalPermission> removalPermission(long companyId, long nodeId) {
    FluentSelect<RemovalPermission> removalOfTheItem = FluentSelect.from(RemovalPermission__.ENTITY)
        .where(RemovalPermission__.COMPANY_ID.is(companyId).and(RemovalPermission__.NODE_ID.is(nodeId)));

    LOG.atDebug()
        .addKeyValue("queryName", "removalPermission")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(removalOfTheItem).preview())
        .log("query");

    return executor.one(removalOfTheItem);
  }

  @Override
  public Mono<Boolean> isMovableItem(long companyId, long nodeId) {
    Condition theItem = MovePermission__.COMPANY_ID.is(companyId)
        .and(MovePermission__.NODE_ID.is(nodeId));
    FluentSelect<MovePermission> movableItem = FluentSelect.from(MovePermission__.ENTITY)
        .where(theItem.and(MovePermission__.CAN_MOVE.is(true)));

    LOG.atDebug()
        .addKeyValue("queryName", "isMovableItem")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(movableItem).preview())
        .log("query");

    return executor.exists(movableItem);
  }

  @Override
  public Mono<Boolean> mayBeHandedOver(long companyId, long nodeId) {
    Condition theItem = HandOverPermission__.COMPANY_ID.is(companyId)
        .and(HandOverPermission__.NODE_ID.is(nodeId));
    FluentSelect<HandOverPermission> itemToHandOver = FluentSelect.from(HandOverPermission__.ENTITY)
        .where(theItem.and(HandOverPermission__.CAN_HAND_OVER.is(true)));

    LOG.atDebug()
        .addKeyValue("queryName", "mayBeHandedOver")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(itemToHandOver).preview())
        .log("query");

    return executor.exists(itemToHandOver);
  }

  @Override
  public Mono<TrashedItem> trashedItem(long companyId, long nodeId) {
    Condition visibleTrashedItem = trashedIn(companyId)
        .and(Node__.ID.is(nodeId))
        .and(RestorePermission__.VISIBLE.is(true));
    FluentSelect<Node> trashedItem = withRestorePermissions()
        .where(visibleTrashedItem);

    LOG.atDebug()
        .addKeyValue("queryName", "trashedItem")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(trashedItem).preview())
        .log("query");

    return executor.one(trashedItem, NodeQueriesImpl::trashedItemOf);
  }

  @Override
  public Mono<RestorePermission> restorePermission(long companyId, long nodeId) {
    FluentSelect<RestorePermission> restoreOfTheItem = FluentSelect.from(RestorePermission__.ENTITY)
        .where(RestorePermission__.COMPANY_ID.is(companyId).and(RestorePermission__.NODE_ID.is(nodeId)));

    LOG.atDebug()
        .addKeyValue("queryName", "restorePermission")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(restoreOfTheItem).preview())
        .log("query");

    return executor.one(restoreOfTheItem);
  }

  @Override
  public Mono<Boolean> isRestorableItem(long companyId, long nodeId) {
    FluentSelect<Node> restorableItem = restorableIn(companyId)
        .where(Node__.ID.is(nodeId));

    LOG.atDebug()
        .addKeyValue("queryName", "isRestorableItem")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(restorableItem).preview())
        .log("query");

    return executor.exists(restorableItem);
  }

  @Override
  public Mono<PurgeableItem> purgeableItem(long companyId, long nodeId) {
    FluentSelect<PurgeableItem> purgeableItem = FluentSelect.from(PurgeableItem__.ENTITY)
        .where(PurgeableItem__.COMPANY_ID.is(companyId).and(PurgeableItem__.NODE_ID.is(nodeId)));

    LOG.atDebug()
        .addKeyValue("queryName", "purgeableItem")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(purgeableItem).preview())
        .log("query");

    return executor.one(purgeableItem);
  }

  @Override
  public Mono<List<PurgeableItem>> longestTrashedIn(long companyId, Instant trashedBefore, int limit) {
    Condition trashedLongEnoughAgo = PurgeableItem__.COMPANY_ID.is(companyId)
        .and(PurgeableItem__.TRASHED_AT.lt(trashedBefore));
    FluentSelect<PurgeableItem> longestTrashedFirst = FluentSelect.from(PurgeableItem__.ENTITY)
        .where(trashedLongEnoughAgo)
        .orderBy(PurgeableItem__.TRASHED_AT.asc(), PurgeableItem__.NODE_ID.asc())
        .limit(limit);

    LOG.atDebug()
        .addKeyValue("queryName", "longestTrashedIn")
        .addKeyValue("companyId", companyId)
        .addKeyValue("limit", limit)
        .addKeyValue("sqlPreview", () -> renderer.render(longestTrashedFirst).preview())
        .log("query");

    return executor.list(longestTrashedFirst);
  }

  @Override
  public Mono<List<Long>> companiesHoldingTrashOlderThan(Instant trashedBefore) {
    FluentSelect<CompanyTrashAge> companiesWithOldTrash = FluentSelect.from(CompanyTrashAge__.ENTITY)
        .where(CompanyTrashAge__.OLDEST_TRASHED_AT.lt(trashedBefore))
        .orderBy(CompanyTrashAge__.COMPANY_ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "companiesHoldingTrashOlderThan")
        .addKeyValue("sqlPreview", () -> renderer.render(companiesWithOldTrash).preview())
        .log("query");

    return executor.list(companiesWithOldTrash, row -> row.read(CompanyTrashAge__.ENTITY).companyId());
  }

  @Override
  public Mono<List<BranchFolder>> listableFoldersBelow(long companyId, long folderId, int depth, int foldersSought) {
    Condition inTheTree = Node__.COMPANY_ID.is(companyId)
        .and(TreeMembership.isAListableFolderBelow(folderId, depth, foldersSought));
    FluentSelect<Node> foldersByName = FluentSelect.from(Node__.ENTITY)
        .join(FolderBranch__.ENTITY).on(FolderBranch__.NODE_ID.eq(Node__.ID))
        .alsoSelect(FolderBranch__.ENTITY)
        .where(inTheTree)
        .orderBy(Node__.NAME.asc(), Node__.ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "listableFoldersBelow")
        .addKeyValue("folderId", folderId)
        .addKeyValue("depth", depth)
        .addKeyValue("sqlPreview", () -> renderer.render(foldersByName).preview())
        .log("query");

    return executor.list(foldersByName, NodeQueriesImpl::branchFolderOf);
  }

  private Mono<Slice<VisibleNode>> pageOf(
      String queryName, ListedFolder folder, ListingOrder order, FluentSelect<Node> visibleNodes, int limit) {
    SortOrder[] listingOrder = order.sortOrders(folder.filters().searchText());
    FluentSelect<Node> inListingOrder = withThumbnail(withActorNames(visibleNodes), folder.filters())
        .orderBy(listingOrder);

    LOG.atDebug()
        .addKeyValue("queryName", queryName)
        .addKeyValue("scope", folder.scope())
        .addKeyValue("limit", limit)
        .addKeyValue("sqlPreview", () -> renderer.render(inListingOrder).preview())
        .log("query");

    return executor.slice(inListingOrder, PageRequest.of(0, limit), row -> visibleNodeOf(row, folder.scope()));
  }

  private static FluentSelect<Node> visibleIn(ListedFolder folder) {
    return switch (folder.scope()) {
      case TopLevel _, ChildrenOf _ -> matchingChildrenIn(folder);
      case SubtreeOf _ -> visibleBelow(folder);
      case SharedWithTheCaller _ -> sharedWithTheCaller(folder);
      case TrashOfTheCaller _ -> restorableFromTheTrashOf(folder.companyId());
    };
  }

  private static FluentSelect<Node> matchingChildrenIn(ListedFolder folder) {
    return matchingTheFilters(visibleChildrenIn(folder), folder.filters(), NodePermission__.CAN_READ.is(true));
  }

  private static FluentSelect<Node> visibleChildrenIn(ListedFolder folder) {
    FluentSelect<Node> visibleChildren = withPermissions()
        .where(visibleLiveChildOf(folder.companyId(), folder.folderId()));

    return switch (folder.scope()) {
      case TopLevel _ -> visibleChildren.where(Node__.KIND_RANK.is(Node.FOLDER));
      case ChildrenOf _, SubtreeOf _, SharedWithTheCaller _, TrashOfTheCaller _ -> visibleChildren;
    };
  }

  private static FluentSelect<Node> visibleBelow(ListedFolder folder) {
    Condition permissionBelowTheFolder = PermissionConditions.permissionOfTheItemBelow(folder.folderId());
    Condition visibleLiveItems = liveIn(folder.companyId())
        .and(SubtreePermission__.VISIBLE.is(true));
    FluentSelect<Node> visibleDescendants = nodesWith(SubtreePermission__.ENTITY, permissionBelowTheFolder)
        .where(visibleLiveItems);

    return matchingTheFilters(visibleDescendants, folder.filters(), SubtreePermission__.CAN_READ.is(true));
  }

  private static FluentSelect<Node> sharedWithTheCaller(ListedFolder folder) {
    Condition permissionByTheShare = PermissionConditions.permissionOfTheSharedItem();
    Condition visibleLiveItems = liveIn(folder.companyId())
        .and(SharedPermission__.VISIBLE.is(true));
    FluentSelect<Node> sharedItems = nodesWith(SharedPermission__.ENTITY, permissionByTheShare)
        .where(visibleLiveItems);

    return matchingTheFilters(sharedItems, folder.filters(), SharedPermission__.CAN_READ.is(true));
  }

  private static FluentSelect<Node> restorableFromTheTrashOf(long companyId) {
    return nodesWith(TrashPermission__.ENTITY, PermissionConditions.permissionOfTheTrashedItem())
        .where(Node__.COMPANY_ID.is(companyId));
  }

  private static FluentSelect<Node> restorableIn(long companyId) {
    Condition restorableTrash = trashedIn(companyId)
        .and(RestorePermission__.CAN_RESTORE.is(true));

    return withRestorePermissions()
        .where(restorableTrash);
  }

  private static FluentSelect<Node> matchingTheFilters(
      FluentSelect<Node> items, ListingFilters filters, Condition readableByTheCaller) {
    FluentSelect<Node> matchingItems = items;

    for (Condition filterCondition : ListingFilterConditions.matching(filters, readableByTheCaller)) {
      matchingItems = matchingItems.where(filterCondition);
    }

    if (filters.withThumbnailOnly()) {
      return matchingItems.where(readableByTheCaller);
    }

    return matchingItems;
  }

  private static FluentSelect<Node> withPermissions() {
    return nodesWith(NodePermission__.ENTITY, PermissionConditions.permissionOfTheItem());
  }

  private static FluentSelect<Node> withRestorePermissions() {
    return nodesWith(RestorePermission__.ENTITY, PermissionConditions.restorePermissionOfTheItem());
  }

  private static FluentSelect<Node> nodesWith(EntityRef<?> permissions, Condition permissionOfTheNode) {
    return FluentSelect.from(Node__.ENTITY)
        .join(permissions).on(permissionOfTheNode)
        .alsoSelect(permissions);
  }

  private static FluentSelect<Node> withActorNames(FluentSelect<Node> nodes) {
    return nodes
        .leftOuterJoin(CREATOR).on(isTheUserIn(CREATOR, Node__.CREATED_BY))
        .leftOuterJoin(MODIFIER).on(isTheUserIn(MODIFIER, Node__.MODIFIED_BY))
        .alsoSelect(CREATOR)
        .alsoSelect(MODIFIER);
  }

  // A file's newest version has one rendition of a kind, so neither join lists an item twice.
  private static FluentSelect<Node> withThumbnail(FluentSelect<Node> nodes, ListingFilters filters) {
    if (filters.withThumbnailOnly()) {
      return nodes
          .join(THUMBNAIL).on(isTheReadyThumbnailOfTheItem())
          .alsoSelect(THUMBNAIL);
    }

    return withThumbnail(nodes);
  }

  private static FluentSelect<Node> withThumbnail(FluentSelect<Node> nodes) {
    return nodes
        .leftOuterJoin(THUMBNAIL).on(isTheReadyThumbnailOfTheItem())
        .alsoSelect(THUMBNAIL);
  }

  // In the join, not in a filter after it: an item without a ready thumbnail stays listed.
  private static Condition isTheReadyThumbnailOfTheItem() {
    Condition sameItem = CurrentRendition__.NODE_ID.of(THUMBNAIL).eq(Node__.ID);
    Condition sameCompany = CurrentRendition__.COMPANY_ID.of(THUMBNAIL).eq(Node__.COMPANY_ID);

    return sameItem
        .and(sameCompany)
        .and(CurrentRendition__.KIND.of(THUMBNAIL).is(Rendition.THUMBNAIL))
        .and(CurrentRendition__.STATUS.of(THUMBNAIL).is(Rendition.READY));
  }

  private static Condition liveIn(long companyId) {
    return Node__.COMPANY_ID.is(companyId)
        .and(Node__.DELETED_AT.isNull());
  }

  private static Condition trashedIn(long companyId) {
    return Node__.COMPANY_ID.is(companyId)
        .and(Node__.DELETED_AT.isNull().not());
  }

  private static Condition visibleLiveChildOf(long companyId, long folderId) {
    return liveIn(companyId)
        .and(Node__.PARENT_ID.is(folderId))
        .and(NodePermission__.VISIBLE.is(true));
  }

  private static Condition visibleLiveItem(long companyId, long nodeId) {
    return liveIn(companyId)
        .and(Node__.ID.is(nodeId))
        .and(NodePermission__.VISIBLE.is(true));
  }

  private static Condition isTheUserIn(EntityRef<AppUser> user, PropertyRef<Node, String> actor) {
    Condition sameSubject = AppUser__.SUB.of(user).eq(actor);
    Condition sameCompany = AppUser__.COMPANY_ID.of(user).eq(Node__.COMPANY_ID);

    return sameSubject.and(sameCompany);
  }

  private static VisibleNode visibleNodeOf(ProjectedRow row, ListingScope scope) {
    return visibleNodeWith(row, capabilitiesReadIn(row, scope));
  }

  private static VisibleNode visibleItemOf(ProjectedRow row) {
    return visibleNodeWith(row, row.read(NodePermission__.ENTITY));
  }

  private static VisibleNode visibleNodeWith(ProjectedRow row, CallerCapabilities capabilities) {
    Node node = row.read(Node__.ENTITY);
    Optional<ActorName> creator = row.readProjectionOptional(CREATOR, ActorName.class);
    Optional<ActorName> modifier = row.readProjectionOptional(MODIFIER, ActorName.class);
    Optional<ThumbnailDimensions> thumbnail = row.readProjectionOptional(THUMBNAIL, ThumbnailDimensions.class);

    return new VisibleNode(node, capabilities, creator, modifier, thumbnail);
  }

  private static CallerCapabilities capabilitiesReadIn(ProjectedRow row, ListingScope scope) {
    return switch (scope) {
      case TopLevel _, ChildrenOf _ -> row.read(NodePermission__.ENTITY);
      case SubtreeOf _ -> row.read(SubtreePermission__.ENTITY);
      case SharedWithTheCaller _ -> row.read(SharedPermission__.ENTITY);
      case TrashOfTheCaller _ -> row.read(TrashPermission__.ENTITY);
    };
  }

  private static TrashedItem trashedItemOf(ProjectedRow row) {
    Node node = row.read(Node__.ENTITY);
    RestorePermission permission = row.read(RestorePermission__.ENTITY);

    return new TrashedItem(node, permission);
  }

  private static BranchFolder branchFolderOf(ProjectedRow row) {
    FolderInTree folder = row.readProjection(Node__.ENTITY, FolderInTree.class);
    FolderBranch branch = row.read(FolderBranch__.ENTITY);

    return new BranchFolder(folder.id(), folder.parentId(), folder.name(), branch.hasSubfolders());
  }

  record FolderInTree(Long id, Long parentId, String name) {
  }
}

interface NodeUpdates {

  Mono<Long> insertFolder(long companyId, long folderId, ItemName name, String creator);

  Mono<Long> insertFile(long companyId, long folderId, ItemName name, StoredContent content, String creator);

  Mono<Long> insertCopyOf(Node sourceFile, long folderId, String name, String copier);

  Mono<Boolean> rename(long companyId, long nodeId, ItemName name, String modifier);

  Mono<Boolean> renameAtRevision(long companyId, long nodeId, long revision, ItemName name, String modifier);

  Mono<Void> move(long companyId, long nodeId, long folderId, String name, String modifier);

  Mono<Void> handOver(long companyId, long nodeId, String newOwner);

  Mono<Boolean> trash(long companyId, long nodeId, Instant trashedAt);

  Mono<Boolean> trashAtRevision(long companyId, long nodeId, long revision, Instant trashedAt);

  Mono<Boolean> restore(long companyId, long nodeId);

  Mono<Boolean> purgeIfTrashedAt(long companyId, long nodeId, Instant trashedAt);

  Mono<Boolean> purgeIfTrashedBefore(long companyId, long nodeId, Instant trashedBefore);

  Mono<Boolean> holdLiveFolder(long companyId, long folderId);

  Mono<Boolean> holdLiveItem(long companyId, long nodeId);

  Mono<Void> holdFolderMovesOf(long companyId);

  Mono<Void> holdTreeShapeOf(long companyId);
}

@Component
class NodeUpdatesImpl implements NodeUpdates {

  private final R2dbcEntityTemplate entityTemplate;
  private final RowLocks rowLocks;
  private final CompanyLocks companyLocks;

  NodeUpdatesImpl(R2dbcEntityTemplate entityTemplate, RowLocks rowLocks, CompanyLocks companyLocks) {
    this.entityTemplate = entityTemplate;
    this.rowLocks = rowLocks;
    this.companyLocks = companyLocks;
  }

  @Override
  public Mono<Long> insertFolder(long companyId, long folderId, ItemName name, String creator) {
    Node newFolder = Node.newFolder(companyId, folderId, name.text(), creator);

    return entityTemplate.insert(newFolder)
        .map(Nodes::idOf);
  }

  @Override
  public Mono<Long> insertFile(long companyId, long folderId, ItemName name, StoredContent content, String creator) {
    short mediaKind = StoredMediaKinds.codeOf(content.type().mediaKind());
    Node newFile = Node.newFile(
        companyId, folderId, name.text(), content.sizeBytes(), mediaKind, content.type().contentType(), creator);

    return entityTemplate.insert(newFile)
        .map(Nodes::idOf);
  }

  @Override
  public Mono<Long> insertCopyOf(Node sourceFile, long folderId, String name, String copier) {
    Node newCopy = Node.newCopyOf(sourceFile, folderId, name, copier);

    return entityTemplate.insert(newCopy)
        .map(Nodes::idOf);
  }

  @Override
  public Mono<Boolean> rename(long companyId, long nodeId, ItemName name, String modifier) {
    return renamed(liveItem(companyId, nodeId), name, modifier);
  }

  @Override
  public Mono<Boolean> renameAtRevision(long companyId, long nodeId, long revision, ItemName name, String modifier) {
    return renamed(unchangedItem(companyId, nodeId, revision), name, modifier);
  }

  @Override
  public Mono<Void> move(long companyId, long nodeId, long folderId, String name, String modifier) {
    Update newPlace = Update.update(Node__.PARENT_ID.name(), folderId)
        .set(Node__.NAME.name(), name)
        .set(Node__.MODIFIED_BY.name(), modifier);

    return entityTemplate.update(Query.query(liveItem(companyId, nodeId)), newPlace, Node.class)
        .then();
  }

  @Override
  public Mono<Void> handOver(long companyId, long nodeId, String newOwner) {
    Update newOwnership = Update.update(Node__.OWNER.name(), newOwner);

    return entityTemplate.update(Query.query(liveItem(companyId, nodeId)), newOwnership, Node.class)
        .then();
  }

  @Override
  public Mono<Boolean> trash(long companyId, long nodeId, Instant trashedAt) {
    return trashed(liveItem(companyId, nodeId), trashedAt);
  }

  @Override
  public Mono<Boolean> trashAtRevision(long companyId, long nodeId, long revision, Instant trashedAt) {
    return trashed(unchangedItem(companyId, nodeId, revision), trashedAt);
  }

  @Override
  public Mono<Boolean> restore(long companyId, long nodeId) {
    Criteria trashedItem = itemOf(companyId, nodeId)
        .and(Node__.DELETED_AT.name()).isNotNull();
    Update noTrashMark = Update.update(Node__.DELETED_AT.name(), null);

    return entityTemplate.update(Query.query(trashedItem), noTrashMark, Node.class)
        .map(restoredRows -> restoredRows > 0);
  }

  @Override
  public Mono<Boolean> purgeIfTrashedAt(long companyId, long nodeId, Instant trashedAt) {
    Criteria trashedThen = purgeableItem(companyId, nodeId)
        .and(PurgeableItem__.TRASHED_AT.name()).is(trashedAt);

    return purged(trashedThen);
  }

  @Override
  public Mono<Boolean> purgeIfTrashedBefore(long companyId, long nodeId, Instant trashedBefore) {
    Criteria trashedLongEnoughAgo = purgeableItem(companyId, nodeId)
        .and(PurgeableItem__.TRASHED_AT.name()).lessThan(trashedBefore);

    return purged(trashedLongEnoughAgo);
  }

  @Override
  public Mono<Boolean> holdLiveFolder(long companyId, long folderId) {
    return rowLocks.sharedOn(Node.class, liveItem(companyId, folderId));
  }

  @Override
  public Mono<Boolean> holdLiveItem(long companyId, long nodeId) {
    return rowLocks.exclusiveOn(Node.class, liveItem(companyId, nodeId));
  }

  @Override
  public Mono<Void> holdFolderMovesOf(long companyId) {
    return companyLocks.exclusiveOn(companyId);
  }

  @Override
  public Mono<Void> holdTreeShapeOf(long companyId) {
    return companyLocks.sharedOn(companyId);
  }

  // A trigger removes everything below the item, and reports no row if the item left the trash or was trashed anew
  // meanwhile.
  private Mono<Boolean> purged(Criteria purgeableItem) {
    return entityTemplate.delete(Query.query(purgeableItem), PurgeableItem.class)
        .map(purgedRows -> purgedRows > 0);
  }

  private Mono<Boolean> trashed(Criteria item, Instant trashedAt) {
    Update trashMark = Update.update(Node__.DELETED_AT.name(), trashedAt);

    return entityTemplate.update(Query.query(item), trashMark, Node.class)
        .map(trashedRows -> trashedRows > 0);
  }

  // Triggers set the time of the change and the next revision.
  private Mono<Boolean> renamed(Criteria item, ItemName name, String modifier) {
    Update newName = Update.update(Node__.NAME.name(), name.text())
        .set(Node__.MODIFIED_BY.name(), modifier);

    return entityTemplate.update(Query.query(item), newName, Node.class)
        .map(renamedRows -> renamedRows > 0);
  }

  private static Criteria purgeableItem(long companyId, long nodeId) {
    return Criteria.where(PurgeableItem__.COMPANY_ID.name()).is(companyId)
        .and(PurgeableItem__.NODE_ID.name()).is(nodeId);
  }

  private static Criteria liveItem(long companyId, long nodeId) {
    return itemOf(companyId, nodeId)
        .and(Node__.DELETED_AT.name()).isNull();
  }

  private static Criteria itemOf(long companyId, long nodeId) {
    return Criteria.where(Node__.COMPANY_ID.name()).is(companyId)
        .and(Node__.ID.name()).is(nodeId);
  }

  private static Criteria unchangedItem(long companyId, long nodeId, long revision) {
    return liveItem(companyId, nodeId)
        .and(Node__.REVISION.name()).is(revision);
  }
}

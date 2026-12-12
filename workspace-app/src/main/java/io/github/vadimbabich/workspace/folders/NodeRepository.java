package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.PropertyRef;
import io.github.vadimbabich.entitymetamodel.runtime.SortOrder;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import io.github.vadimbabich.workspace.domain.CallerCapabilities;
import io.github.vadimbabich.workspace.domain.FolderBranch;
import io.github.vadimbabich.workspace.domain.FolderBranch__;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.NodeDepth;
import io.github.vadimbabich.workspace.domain.NodeDepth__;
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.domain.RootPermission;
import io.github.vadimbabich.workspace.domain.RootPermission__;
import io.github.vadimbabich.workspace.domain.SharedPermission__;
import io.github.vadimbabich.workspace.domain.SubtreePermission__;
import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SharedWithTheCaller;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.query.ListingFilterConditions;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingKeyset;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.query.NameFold;
import io.github.vadimbabich.workspace.query.PermissionConditions;
import io.github.vadimbabich.workspace.query.TreeMembership;
import java.util.List;
import java.util.Objects;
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

  Mono<Boolean> isListableFolder(long companyId, long folderId);

  Mono<Slice<VisibleNode>> firstPageIn(ListedFolder folder, ListingOrder order, int limit);

  Mono<Slice<VisibleNode>> pageAfter(ListedFolder folder, ListingOrder order, long anchorId, int limit);

  Mono<Boolean> isVisibleChildIn(ListedFolder folder, long nodeId);

  Mono<Boolean> isVisibleItem(long companyId, long nodeId);

  Mono<VisibleNode> visibleItem(long companyId, long nodeId);

  Mono<Long> visibleChildNamed(long companyId, long folderId, String name);

  Mono<List<BranchFolder>> listableFoldersBelow(long companyId, long folderId, int depth, int foldersSought);
}

@Component
class NodeQueriesImpl implements NodeQueries {

  private static final Logger LOG = LoggerFactory.getLogger(NodeQueriesImpl.class);
  private static final EntityRef<AppUser> CREATOR = AppUser__.ENTITY.as("creator");
  private static final EntityRef<AppUser> MODIFIER = AppUser__.ENTITY.as("modifier");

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
        .map(rootFolder -> Objects.requireNonNull(rootFolder.id()));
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
    FluentSelect<Node> visibleItem = withActorNames(withPermissions())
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
        .map(child -> Objects.requireNonNull(child.id()));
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
    FluentSelect<Node> inListingOrder = withActorNames(visibleNodes).orderBy(listingOrder);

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
      case ChildrenOf _, SubtreeOf _, SharedWithTheCaller _ -> visibleChildren;
    };
  }

  private static FluentSelect<Node> visibleBelow(ListedFolder folder) {
    Condition liveItemsBelow = liveIn(folder.companyId());
    FluentSelect<Node> visibleDescendants = FluentSelect.from(Node__.ENTITY)
        .join(SubtreePermission__.ENTITY).on(PermissionConditions.permissionOfTheItemBelow(folder.folderId()))
        .alsoSelect(SubtreePermission__.ENTITY)
        .where(liveItemsBelow.and(SubtreePermission__.VISIBLE.is(true)));

    return matchingTheFilters(visibleDescendants, folder.filters(), SubtreePermission__.CAN_READ.is(true));
  }

  private static FluentSelect<Node> sharedWithTheCaller(ListedFolder folder) {
    Condition liveSharedItems = liveIn(folder.companyId());
    FluentSelect<Node> sharedItems = FluentSelect.from(Node__.ENTITY)
        .join(SharedPermission__.ENTITY).on(PermissionConditions.permissionOfTheSharedItem())
        .alsoSelect(SharedPermission__.ENTITY)
        .where(liveSharedItems.and(SharedPermission__.VISIBLE.is(true)));

    return matchingTheFilters(sharedItems, folder.filters(), SharedPermission__.CAN_READ.is(true));
  }

  private static FluentSelect<Node> matchingTheFilters(
      FluentSelect<Node> items, ListingFilters filters, Condition readableByTheCaller) {
    FluentSelect<Node> matchingItems = items;

    for (Condition filterCondition : ListingFilterConditions.matching(filters, readableByTheCaller)) {
      matchingItems = matchingItems.where(filterCondition);
    }

    return matchingItems;
  }

  private static FluentSelect<Node> withPermissions() {
    return FluentSelect.from(Node__.ENTITY)
        .join(NodePermission__.ENTITY).on(PermissionConditions.permissionOfTheItem())
        .alsoSelect(NodePermission__.ENTITY);
  }

  private static FluentSelect<Node> withActorNames(FluentSelect<Node> nodes) {
    return nodes
        .leftOuterJoin(CREATOR).on(isTheUserIn(CREATOR, Node__.CREATED_BY))
        .leftOuterJoin(MODIFIER).on(isTheUserIn(MODIFIER, Node__.MODIFIED_BY))
        .alsoSelect(CREATOR)
        .alsoSelect(MODIFIER);
  }

  private static Condition liveIn(long companyId) {
    return Node__.COMPANY_ID.is(companyId)
        .and(Node__.DELETED_AT.isNull());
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

    return new VisibleNode(node, capabilities, creator, modifier);
  }

  private static CallerCapabilities capabilitiesReadIn(ProjectedRow row, ListingScope scope) {
    return switch (scope) {
      case TopLevel _, ChildrenOf _ -> row.read(NodePermission__.ENTITY);
      case SubtreeOf _ -> row.read(SubtreePermission__.ENTITY);
      case SharedWithTheCaller _ -> row.read(SharedPermission__.ENTITY);
    };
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

  Mono<Boolean> rename(long companyId, long nodeId, ItemName name, String modifier);

  Mono<Boolean> renameAtRevision(long companyId, long nodeId, long revision, ItemName name, String modifier);
}

@Component
class NodeUpdatesImpl implements NodeUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  NodeUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  @Override
  public Mono<Long> insertFolder(long companyId, long folderId, ItemName name, String creator) {
    Node newFolder = Node.newFolder(companyId, folderId, name.text(), creator);

    return entityTemplate.insert(newFolder)
        .map(insertedFolder -> Objects.requireNonNull(insertedFolder.id()));
  }

  @Override
  public Mono<Boolean> rename(long companyId, long nodeId, ItemName name, String modifier) {
    return renamed(liveItem(companyId, nodeId), name, modifier);
  }

  @Override
  public Mono<Boolean> renameAtRevision(long companyId, long nodeId, long revision, ItemName name, String modifier) {
    Criteria unchangedItem = liveItem(companyId, nodeId)
        .and(Node__.REVISION.name()).is(revision);

    return renamed(unchangedItem, name, modifier);
  }

  // The time of the change and the next revision are the database's: its triggers set both.
  private Mono<Boolean> renamed(Criteria item, ItemName name, String modifier) {
    Update newName = Update.update(Node__.NAME.name(), name.text())
        .set(Node__.MODIFIED_BY.name(), modifier);

    return entityTemplate.update(Query.query(item), newName, Node.class)
        .map(renamedRows -> renamedRows > 0);
  }

  private static Criteria liveItem(long companyId, long nodeId) {
    return Criteria.where(Node__.COMPANY_ID.name()).is(companyId)
        .and(Node__.ID.name()).is(nodeId)
        .and(Node__.DELETED_AT.name()).isNull();
  }
}

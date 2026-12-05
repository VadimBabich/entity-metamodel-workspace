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
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.domain.SubtreePermission__;
import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.query.ListingFilterConditions;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingKeyset;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.query.PermissionConditions;
import io.github.vadimbabich.workspace.query.TreeMembership;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface NodeRepository extends Repository<Node, Long>, NodeQueries {
}

interface NodeQueries {

  Mono<Long> rootOf(long companyId);

  Mono<Boolean> isListableFolder(long companyId, long folderId);

  Mono<Slice<VisibleNode>> firstPageIn(ListedFolder folder, ListingOrder order, int limit);

  Mono<Slice<VisibleNode>> pageAfter(ListedFolder folder, ListingOrder order, long anchorId, int limit);

  Mono<Boolean> isVisibleChildIn(ListedFolder folder, long nodeId);

  Mono<Boolean> isVisibleItem(long companyId, long nodeId);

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
        .addArgument(companyId)
        .addArgument(() -> renderer.render(root).preview())
        .log("rootOf company {}: {}");

    return executor.one(root)
        .map(rootFolder -> Objects.requireNonNull(rootFolder.id()));
  }

  @Override
  public Mono<Boolean> isListableFolder(long companyId, long folderId) {
    Condition liveFolder = liveIn(companyId)
        .and(Node__.ID.is(folderId))
        .and(Node__.KIND_RANK.is(Node.FOLDER));
    FluentSelect<Node> listableFolder = withPermissions()
        .where(liveFolder.and(NodePermission__.CAN_LIST.is(true)));

    return exists("isListableFolder", folderId, listableFolder);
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

    return exists("isVisibleChildIn", folder.scope(), visibleChild);
  }

  @Override
  public Mono<Boolean> isVisibleItem(long companyId, long nodeId) {
    Condition liveItem = liveIn(companyId)
        .and(Node__.ID.is(nodeId));
    FluentSelect<Node> visibleItem = withPermissions()
        .where(liveItem.and(NodePermission__.VISIBLE.is(true)));

    return exists("isVisibleItem", nodeId, visibleItem);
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
        .addArgument(folderId)
        .addArgument(depth)
        .addArgument(() -> renderer.render(foldersByName).preview())
        .log("listableFoldersBelow {}, {} levels: {}");

    return executor.list(foldersByName, NodeQueriesImpl::branchFolderOf);
  }

  private static FluentSelect<Node> visibleIn(ListedFolder folder) {
    return switch (folder.scope()) {
      case TopLevel _, ChildrenOf _ -> matchingChildrenIn(folder);
      case SubtreeOf _ -> visibleBelow(folder);
    };
  }

  private static FluentSelect<Node> matchingChildrenIn(ListedFolder folder) {
    return matchingTheFilters(visibleChildrenIn(folder), folder.filters(), NodePermission__.CAN_READ.is(true));
  }

  private static FluentSelect<Node> visibleChildrenIn(ListedFolder folder) {
    Condition liveChildren = liveIn(folder.companyId())
        .and(Node__.PARENT_ID.is(folder.folderId()));
    FluentSelect<Node> visibleChildren = withPermissions()
        .where(liveChildren.and(NodePermission__.VISIBLE.is(true)));

    return switch (folder.scope()) {
      case TopLevel _ -> visibleChildren.where(Node__.KIND_RANK.is(Node.FOLDER));
      case ChildrenOf _, SubtreeOf _ -> visibleChildren;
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

  private static Condition isTheUserIn(EntityRef<AppUser> user, PropertyRef<Node, String> actor) {
    Condition sameSubject = AppUser__.SUB.of(user).eq(actor);
    Condition sameCompany = AppUser__.COMPANY_ID.of(user).eq(Node__.COMPANY_ID);

    return sameSubject.and(sameCompany);
  }

  private Mono<Boolean> exists(String queryName, Object subject, FluentSelect<Node> probe) {
    LOG.atDebug()
        .addArgument(queryName)
        .addArgument(subject)
        .addArgument(() -> renderer.renderExistsProbe(probe).preview())
        .log("{} {}: {}");

    return executor.exists(probe);
  }

  private Mono<Slice<VisibleNode>> pageOf(
      String queryName, ListedFolder folder, ListingOrder order, FluentSelect<Node> visibleNodes, int limit) {
    SortOrder[] listingOrder = order.sortOrders(folder.filters().searchText());
    FluentSelect<Node> inListingOrder = withActorNames(visibleNodes).orderBy(listingOrder);

    LOG.atDebug()
        .addArgument(queryName)
        .addArgument(folder.scope())
        .addArgument(limit)
        .addArgument(() -> renderer.render(inListingOrder).preview())
        .log("{} {}, page of {} rows: {}");

    return executor.slice(inListingOrder, PageRequest.of(0, limit), row -> visibleNodeOf(row, folder.scope()));
  }

  private static VisibleNode visibleNodeOf(ProjectedRow row, ListingScope scope) {
    Node node = row.read(Node__.ENTITY);
    Optional<ActorName> creator = row.readProjectionOptional(CREATOR, ActorName.class);
    Optional<ActorName> modifier = row.readProjectionOptional(MODIFIER, ActorName.class);

    return new VisibleNode(node, capabilitiesReadIn(row, scope), creator, modifier);
  }

  private static CallerCapabilities capabilitiesReadIn(ProjectedRow row, ListingScope scope) {
    return switch (scope) {
      case TopLevel _, ChildrenOf _ -> row.read(NodePermission__.ENTITY);
      case SubtreeOf _ -> row.read(SubtreePermission__.ENTITY);
    };
  }

  private static BranchFolder branchFolderOf(ProjectedRow row) {
    FolderInTree folder = row.readProjection(Node__.ENTITY, FolderInTree.class);
    FolderBranch branch = row.read(FolderBranch__.ENTITY);

    return new BranchFolder(folder.id(), folder.parentId(), folder.name(), branch.hasSubfolders());
  }
}

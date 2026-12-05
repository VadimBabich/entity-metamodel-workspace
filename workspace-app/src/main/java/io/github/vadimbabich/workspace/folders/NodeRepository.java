package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.PropertyRef;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.NodePermission__;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.query.PermissionConditions;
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

  Mono<Slice<VisibleNode>> firstPageIn(ListedFolder folder, int limit);

  Mono<Slice<VisibleNode>> pageAfter(ListedFolder folder, long anchorId, int limit);

  Mono<Boolean> isListedIn(ListedFolder folder, long nodeId);
}

@Component
class NodeQueriesImpl implements NodeQueries {

  private static final Logger LOG = LoggerFactory.getLogger(NodeQueriesImpl.class);
  private static final EntityRef<AppUser> CREATOR = AppUser__.ENTITY.as("creator");
  private static final EntityRef<AppUser> MODIFIER = AppUser__.ENTITY.as("modifier");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;
  private final ListingOrder listingOrder;

  NodeQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer, ListingOrder listingOrder) {
    this.executor = executor;
    this.renderer = renderer;
    this.listingOrder = listingOrder;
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
    Condition liveFolder = Node__.COMPANY_ID.is(companyId)
        .and(Node__.ID.is(folderId))
        .and(Node__.KIND_RANK.is(Node.FOLDER))
        .and(Node__.DELETED_AT.isNull());
    FluentSelect<Node> listableFolder = withPermissions()
        .where(liveFolder.and(NodePermission__.CAN_LIST.is(true)));

    LOG.atDebug()
        .addArgument(folderId)
        .addArgument(() -> renderer.renderExistsProbe(listableFolder).preview())
        .log("isListableFolder {}: {}");

    return executor.exists(listableFolder);
  }

  @Override
  public Mono<Slice<VisibleNode>> firstPageIn(ListedFolder folder, int limit) {
    return pageOf("firstPageIn", folder, visibleIn(folder), limit);
  }

  @Override
  public Mono<Slice<VisibleNode>> pageAfter(ListedFolder folder, long anchorId, int limit) {
    FluentSelect<Node> visibleAfterTheAnchor = visibleIn(folder)
        .where(listingOrder.after(anchorId));

    return pageOf("pageAfter", folder, visibleAfterTheAnchor, limit);
  }

  @Override
  public Mono<Boolean> isListedIn(ListedFolder folder, long nodeId) {
    FluentSelect<Node> visibleNode = visibleIn(folder)
        .where(Node__.ID.is(nodeId));

    LOG.atDebug()
        .addArgument(folder.scope())
        .addArgument(() -> renderer.renderExistsProbe(visibleNode).preview())
        .log("isListedIn {}: {}");

    return executor.exists(visibleNode);
  }

  private FluentSelect<Node> visibleIn(ListedFolder folder) {
    Condition liveChildren = Node__.COMPANY_ID.is(folder.companyId())
        .and(Node__.PARENT_ID.is(folder.folderId()))
        .and(Node__.DELETED_AT.isNull());
    FluentSelect<Node> visibleChildren = withPermissions()
        .where(liveChildren.and(NodePermission__.VISIBLE.is(true)));

    return switch (folder.scope()) {
      case TopLevel _ -> visibleChildren.where(Node__.KIND_RANK.is(Node.FOLDER));
      case ChildrenOf _ -> visibleChildren;
    };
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

  private static Condition isTheUserIn(EntityRef<AppUser> user, PropertyRef<Node, String> actor) {
    Condition sameSubject = AppUser__.SUB.of(user).eq(actor);
    Condition sameCompany = AppUser__.COMPANY_ID.of(user).eq(Node__.COMPANY_ID);

    return sameSubject.and(sameCompany);
  }

  private Mono<Slice<VisibleNode>> pageOf(
      String queryName, ListedFolder folder, FluentSelect<Node> visibleNodes, int limit) {
    FluentSelect<Node> inListingOrder = withActorNames(visibleNodes).orderBy(listingOrder.sortOrders());

    LOG.atDebug()
        .addArgument(queryName)
        .addArgument(folder.scope())
        .addArgument(limit)
        .addArgument(() -> renderer.render(inListingOrder).preview())
        .log("{} {}, page of {} rows: {}");

    return executor.slice(inListingOrder, PageRequest.of(0, limit), NodeQueriesImpl::visibleNodeOf);
  }

  private static VisibleNode visibleNodeOf(ProjectedRow row) {
    Node node = row.read(Node__.ENTITY);
    Optional<ActorName> creator = row.readProjectionOptional(CREATOR, ActorName.class);
    Optional<ActorName> modifier = row.readProjectionOptional(MODIFIER, ActorName.class);

    return new VisibleNode(node, row.read(NodePermission__.ENTITY), creator, modifier);
  }
}

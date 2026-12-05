package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.FoldersApi;
import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.Capabilities;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.domain.NodePermission;
import io.github.vadimbabich.workspace.identity.Caller;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class FoldersController implements FoldersApi {

  private final FolderListingService listing;

  FoldersController(FolderListingService listing) {
    this.listing = listing;
  }

  @Override
  public Mono<NodePage> listTopLevelFolders(Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(caller -> listing.topLevelFolders(caller, limit, cursor))
        .map(FoldersController::pageOf);
  }

  @Override
  public Mono<NodePage> listFolderChildren(
      Long folderId, Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(caller -> listing.children(caller, folderId, limit, cursor))
        .map(FoldersController::pageOf);
  }

  private static NodePage pageOf(VisibleNodePage visiblePage) {
    List<Node> items = new ArrayList<>();

    for (VisibleNode visibleNode : visiblePage.nodes()) {
      Node item = toContract(visibleNode);
      visiblePage.parentIdShown().ifPresent(item::parentId);

      items.add(item);
    }

    NodePage page = new NodePage(items);
    visiblePage.nextCursor().ifPresent(page::nextCursor);

    return page;
  }

  private static Node toContract(VisibleNode visibleNode) {
    io.github.vadimbabich.workspace.domain.Node node = visibleNode.node();
    NodeKind kind = kindOf(node);
    Capabilities capabilities = capabilitiesOf(visibleNode.permission());
    OffsetDateTime createdAt = utcOf(node.createdAt());
    OffsetDateTime modifiedAt = utcOf(node.modifiedAt());
    Actor creator = actorOf(node.createdBy(), visibleNode.creator());
    Actor modifier = actorOf(node.modifiedBy(), visibleNode.modifier());

    return new Node(node.id(), kind, node.name(), createdAt, creator, modifiedAt, modifier, capabilities)
        .sizeBytes(node.sizeBytes());
  }

  private static Capabilities capabilitiesOf(NodePermission permission) {
    return new Capabilities(
        permission.canList(), permission.canRead(), permission.canWrite(), permission.canDelete(),
        permission.canAssign());
  }

  private static NodeKind kindOf(io.github.vadimbabich.workspace.domain.Node node) {
    if (node.isFolder()) {
      return NodeKind.FOLDER;
    }

    return NodeKind.FILE;
  }

  private static OffsetDateTime utcOf(@Nullable Instant instant) {
    return Objects.requireNonNull(instant).atOffset(ZoneOffset.UTC);
  }

  private static Actor actorOf(@Nullable String subject, Optional<ActorName> knownUser) {
    Actor actor = new Actor(Objects.requireNonNull(subject));

    knownUser.map(ActorName::getDisplayName).ifPresent(actor::displayName);

    return actor;
  }
}

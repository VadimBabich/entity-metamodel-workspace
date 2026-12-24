package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.Capabilities;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.contract.model.ThumbnailSize;
import io.github.vadimbabich.workspace.domain.CallerCapabilities;
import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SharedWithTheCaller;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.folders.ListingScope.TrashOfTheCaller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

final class NodePages {

  private NodePages() {
  }

  static NodePage pageOf(VisibleNodePage visiblePage) {
    List<Node> items = new ArrayList<>();

    for (VisibleNode visibleNode : visiblePage.nodes()) {
      Node contractNode = toContract(visibleNode);
      Optional<Long> shownParentId = parentIdShownIn(visiblePage.scope(), visibleNode);

      shownParentId.map(WireIdentifiers::wireFormOf).ifPresent(contractNode::setParentId);
      items.add(contractNode);
    }

    NodePage page = new NodePage(items);
    visiblePage.nextCursor().ifPresent(page::setNextCursor);

    return page;
  }

  static NodePage trashPageOf(VisibleNodePage trashedItems, Duration retention) {
    NodePage page = pageOf(trashedItems);

    for (Node trashedItem : page.getItems()) {
      OffsetDateTime trashedAt = Objects.requireNonNull(trashedItem.getTrashedAt());

      trashedItem.setPurgeAt(trashedAt.plus(retention));
    }

    return page;
  }

  static Item itemOf(ReadItem readItem, ItemView view) {
    Item contractItem = new Item();

    describe(contractItem, readItem.visibleNode());
    readItem.shownParentId().map(WireIdentifiers::wireFormOf).ifPresent(contractItem::setParentId);

    if (view == ItemView.FULL) {
      readItem.currentVersionId().map(WireIdentifiers::wireFormOf).ifPresent(contractItem::setVersion);
    }

    return contractItem;
  }

  static OffsetDateTime utcOf(@Nullable Instant instant) {
    return Objects.requireNonNull(instant).atOffset(ZoneOffset.UTC);
  }

  static Actor actorOf(@Nullable String subject, @Nullable ActorName knownUser) {
    Actor actor = new Actor(Objects.requireNonNull(subject));

    if (knownUser != null) {
      actor.displayName(knownUser.getDisplayName());
    }

    return actor;
  }

  // Shown only where the caller may list the parent: the root's id is not part of the API, and the folder of a shared
  // or trashed item may be out of reach.
  private static Optional<Long> parentIdShownIn(ListingScope scope, VisibleNode visibleNode) {
    return switch (scope) {
      case TopLevel _, SharedWithTheCaller _, TrashOfTheCaller _ -> Optional.empty();
      case ChildrenOf _, SubtreeOf _ -> Optional.ofNullable(visibleNode.node().parentId());
    };
  }

  private static Node toContract(VisibleNode visibleNode) {
    Node contractNode = new Node();

    describe(contractNode, visibleNode);

    return contractNode;
  }

  private static void describe(Node contractNode, VisibleNode visibleNode) {
    io.github.vadimbabich.workspace.domain.Node storedNode = visibleNode.node();

    contractNode.setId(WireIdentifiers.wireFormOf(Nodes.idOf(storedNode)));
    contractNode.setKind(kindOf(storedNode));
    contractNode.setName(storedNode.name());

    contractNode.setCreatedAt(utcOf(storedNode.createdAt()));
    contractNode.setCreatedBy(actorOf(storedNode.createdBy(), visibleNode.creator().orElse(null)));
    contractNode.setModifiedAt(utcOf(storedNode.modifiedAt()));
    contractNode.setModifiedBy(actorOf(storedNode.modifiedBy(), visibleNode.modifier().orElse(null)));

    contractNode.setMetadata(metadataShownTo(visibleNode));
    contractNode.setCapabilities(capabilitiesOf(visibleNode.capabilities()));

    contractNode.setContentType(storedNode.contentType());
    StoredMediaKinds.kindOf(storedNode.mediaKind()).ifPresent(contractNode::setMediaKind);

    if (!storedNode.isFolder()) {
      contractNode.setSizeBytes(storedNode.sizeBytes());
    }

    if (storedNode.deletedAt() != null) {
      contractNode.setTrashedAt(utcOf(storedNode.deletedAt()));
    }

    thumbnailShownTo(visibleNode).ifPresent(contractNode::setThumbnail);
  }

  // The thumbnail shows the content, so it needs the right to read.
  private static Optional<ThumbnailSize> thumbnailShownTo(VisibleNode visibleNode) {
    if (!Boolean.TRUE.equals(visibleNode.capabilities().canRead())) {
      return Optional.empty();
    }

    if (visibleNode.node().deletedAt() != null) {
      return Optional.empty();
    }

    return visibleNode.thumbnail()
        .map(thumbnail -> new ThumbnailSize(thumbnail.width(), thumbnail.height()));
  }

  private static NodeKind kindOf(io.github.vadimbabich.workspace.domain.Node storedNode) {
    if (storedNode.isFolder()) {
      return NodeKind.FOLDER;
    }

    return NodeKind.FILE;
  }

  private static Capabilities capabilitiesOf(CallerCapabilities granted) {
    return new Capabilities(
        granted.canList(), granted.canRead(), granted.canWrite(), granted.canDelete(), granted.canAssign());
  }

  private static Map<String, String> metadataShownTo(VisibleNode visibleNode) {
    if (!Boolean.TRUE.equals(visibleNode.capabilities().canRead())) {
      return Map.of();
    }

    SortedMap<String, String> pairsInKeyOrder = new TreeMap<>(visibleNode.node().userMetadata().pairs());

    return Collections.unmodifiableSortedMap(pairsInKeyOrder);
  }
}

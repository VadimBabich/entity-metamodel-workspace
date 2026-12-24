package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Nodes.idOf;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class ItemService {

  private final NodeRepository nodes;
  private final VersionRepository versions;
  private final RenditionRepository renditions;
  private final LiveItems liveItems;

  ItemService(
      NodeRepository nodes, VersionRepository versions, RenditionRepository renditions, LiveItems liveItems) {
    this.nodes = nodes;
    this.versions = versions;
    this.renditions = renditions;
    this.liveItems = liveItems;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<ReadItem> itemById(Caller caller, long itemId) {
    return liveItems.visibleItemOrNotFound(caller, itemId)
        .flatMap(visibleItem -> describedFor(caller.companyId(), visibleItem));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<Page<VersionEntry>> versionsOf(Caller caller, long fileId, Pageable pageRequest) {
    return liveItems.visibleItemOrNotFound(caller, fileId)
        .flatMap(ItemService::readableFileOrRefused)
        .flatMap(_ -> versions.newestFirst(caller.companyId(), fileId, pageRequest));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<ServedContent> currentContentOf(Caller caller, long fileId) {
    return liveItems.visibleItemOrNotFound(caller, fileId)
        .flatMap(ItemService::readableFileOrRefused)
        .flatMap(file -> served(file, versions.currentContentOf(caller.companyId(), fileId)));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<ServedContent> contentOf(Caller caller, long fileId, long versionId) {
    return liveItems.visibleItemOrNotFound(caller, fileId)
        .flatMap(ItemService::readableFileOrRefused)
        .flatMap(file -> served(file, versions.contentOf(caller.companyId(), fileId, versionId)));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<ServedThumbnail> thumbnailOf(Caller caller, long fileId) {
    return liveItems.visibleItemOrNotFound(caller, fileId)
        .flatMap(ItemService::readableFileOrRefused)
        .flatMap(_ -> renditions.currentThumbnailOf(caller.companyId(), fileId))
        .switchIfEmpty(refused(ProblemCondition.THUMBNAIL_NOT_FOUND));
  }

  private static Mono<ServedContent> served(Node file, Mono<VersionContent> versionContent) {
    return versionContent
        .map(content -> new ServedContent(file.name(), content.version(), content.blob()))
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND));
  }

  private static Mono<Node> readableFileOrRefused(VisibleNode visibleItem) {
    Node item = visibleItem.node();

    if (item.isFolder()) {
      return refused(ProblemCondition.ITEM_NOT_FOUND);
    }

    return grantedOrRefused(visibleItem.capabilities().canRead(), item);
  }

  private Mono<ReadItem> describedFor(long companyId, VisibleNode visibleItem) {
    Node item = visibleItem.node();
    Mono<Optional<Long>> shownParentId = shownParentIdOf(companyId, item);
    Mono<Optional<Long>> currentVersionId = currentVersionIdOf(companyId, visibleItem);

    return shownParentId.zipWhen(
        _ -> currentVersionId,
        (parentId, versionId) -> new ReadItem(visibleItem, parentId, versionId));
  }

  private Mono<Optional<Long>> shownParentIdOf(long companyId, Node item) {
    Long parentId = item.parentId();

    if (parentId == null) {
      return Mono.just(Optional.empty());
    }

    return nodes.isListableFolder(companyId, parentId)
        .map(listable -> shownWhenListable(parentId, listable));
  }

  private static Optional<Long> shownWhenListable(long parentId, boolean listable) {
    if (!listable) {
      return Optional.empty();
    }

    return Optional.of(parentId);
  }

  private Mono<Optional<Long>> currentVersionIdOf(long companyId, VisibleNode visibleItem) {
    Node item = visibleItem.node();

    if (item.isFolder()) {
      return Mono.just(Optional.empty());
    }

    if (!Boolean.TRUE.equals(visibleItem.capabilities().canRead())) {
      return Mono.just(Optional.empty());
    }

    return versions.currentVersionOf(companyId, idOf(item))
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty());
  }
}

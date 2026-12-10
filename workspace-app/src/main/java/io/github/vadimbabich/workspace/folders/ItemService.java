package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.Objects;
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

  ItemService(NodeRepository nodes, VersionRepository versions) {
    this.nodes = nodes;
    this.versions = versions;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<ReadItem> itemById(Caller caller, long itemId) {
    return visibleItemOrNotFound(caller, itemId)
        .flatMap(visibleItem -> describedFor(caller.companyId(), visibleItem));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Mono<Page<VersionEntry>> versionsOf(Caller caller, long fileId, Pageable pageRequest) {
    return visibleItemOrNotFound(caller, fileId)
        .flatMap(visibleItem -> versionsOfAReadableFile(caller.companyId(), visibleItem, pageRequest));
  }

  private Mono<VisibleNode> visibleItemOrNotFound(Caller caller, long itemId) {
    return nodes.visibleItem(caller.companyId(), itemId)
        .switchIfEmpty(Mono.error(() -> new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND)));
  }

  private Mono<Page<VersionEntry>> versionsOfAReadableFile(
      long companyId, VisibleNode visibleItem, Pageable pageRequest) {
    Node item = visibleItem.node();

    if (item.isFolder()) {
      return Mono.error(() -> new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND));
    }

    if (!Boolean.TRUE.equals(visibleItem.capabilities().canRead())) {
      return Mono.error(() -> new ProblemConditionException(ProblemCondition.PERMISSION_DENIED));
    }

    return versions.newestFirst(companyId, Objects.requireNonNull(item.id()), pageRequest);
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

    return versions.currentVersionOf(companyId, Objects.requireNonNull(item.id()))
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty());
  }
}

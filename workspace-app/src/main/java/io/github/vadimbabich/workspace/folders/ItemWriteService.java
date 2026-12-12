package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.RootPermission;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import io.r2dbc.postgresql.api.PostgresqlException;
import java.util.Optional;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class ItemWriteService {

  private static final String ASSIGNED_CHARACTERS_RULE = "node_name_assigned_check";

  private final NodeRepository nodes;
  private final ItemService items;
  private final FolderProperties folders;

  ItemWriteService(NodeRepository nodes, ItemService items, FolderProperties folders) {
    this.nodes = nodes;
    this.items = items;
    this.folders = folders;
  }

  @Transactional
  Mono<ReadItem> createFolderIn(Caller caller, long folderId, ItemName name) {
    return writableFolder(caller, folderId)
        .flatMap(_ -> nodes.depthOf(caller.companyId(), folderId))
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .flatMap(this::aboveTheGreatestDepthOrRefused)
        .flatMap(_ -> insertedFolder(caller, folderId, name))
        .delayUntil(_ -> stillWritableFolder(caller, folderId))
        .flatMap(createdFolderId -> items.itemById(caller, createdFolderId));
  }

  @Transactional
  Mono<ReadItem> createTopLevelFolder(Caller caller, ItemName name) {
    return writableRoot(caller)
        .flatMap(rootId -> insertedFolder(caller, rootId, name))
        .delayUntil(_ -> stillWritableRoot(caller))
        .flatMap(createdFolderId -> items.itemById(caller, createdFolderId));
  }

  @Transactional(readOnly = true)
  Mono<Optional<Long>> visibleItemHolding(Caller caller, long folderId, ItemName name) {
    return nodes.visibleChildNamed(caller.companyId(), folderId, name.text())
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty());
  }

  private Mono<Long> insertedFolder(Caller caller, long folderId, ItemName name) {
    return nodes.insertFolder(caller.companyId(), folderId, name, caller.sub())
        .onErrorMap(DataIntegrityViolationException.class, violation -> refusalOf(violation, folderId, name));
  }

  private Mono<VisibleNode> writableFolder(Caller caller, long folderId) {
    return nodes.visibleItem(caller.companyId(), folderId)
        .filter(visibleItem -> visibleItem.node().isFolder())
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND))
        .flatMap(ItemWriteService::writableOrRefused);
  }

  private Mono<Long> writableRoot(Caller caller) {
    return nodes.rootPermission(caller.companyId())
        .switchIfEmpty(Mono.error(() -> new IllegalStateException("the caller's company has no root folder")))
        .flatMap(ItemWriteService::rootIdOrRefused);
  }

  // Not redundant after the first check: a write may wait for another transaction's name, and only a statement
  // started afterwards sees a policy lowered meanwhile. Refusing here rolls the write back.
  private Mono<VisibleNode> stillWritableFolder(Caller caller, long folderId) {
    return writableFolder(caller, folderId);
  }

  private Mono<Long> stillWritableRoot(Caller caller) {
    return writableRoot(caller);
  }

  private static Throwable refusalOf(DataIntegrityViolationException violation, long folderId, ItemName name) {
    if (violation instanceof DuplicateKeyException) {
      return new NameTakenException(folderId, name, violation);
    }

    if (ASSIGNED_CHARACTERS_RULE.equals(constraintBrokenBy(violation))) {
      return new ProblemConditionException(ProblemCondition.INVALID_NAME);
    }

    return violation;
  }

  private static String constraintBrokenBy(DataIntegrityViolationException violation) {
    Throwable databaseError = NestedExceptionUtils.getMostSpecificCause(violation);

    if (!(databaseError instanceof PostgresqlException refusal)) {
      return "";
    }

    return refusal.getErrorDetails().getConstraintName().orElse("");
  }

  private Mono<Integer> aboveTheGreatestDepthOrRefused(int folderDepth) {
    if (folderDepth >= folders.greatestDepth()) {
      return refused(ProblemCondition.FOLDER_TOO_DEEP);
    }

    return Mono.just(folderDepth);
  }

  private static Mono<VisibleNode> writableOrRefused(VisibleNode visibleItem) {
    return grantedOrRefused(visibleItem.capabilities().canWrite(), visibleItem);
  }

  private static Mono<Long> rootIdOrRefused(RootPermission permissionOnTheRoot) {
    return grantedOrRefused(permissionOnTheRoot.canWrite(), permissionOnTheRoot.nodeId());
  }

  private static <T> Mono<T> grantedOrRefused(Boolean canWrite, T writable) {
    if (!Boolean.TRUE.equals(canWrite)) {
      return refused(ProblemCondition.PERMISSION_DENIED);
    }

    return Mono.just(writable);
  }

  private static <T> Mono<T> refused(ProblemCondition condition) {
    return Mono.error(() -> new ProblemConditionException(condition));
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.confirmedOr;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.missingRoot;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.RootPermission;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
class WritableFolders {

  private final NodeRepository nodes;

  WritableFolders(NodeRepository nodes) {
    this.nodes = nodes;
  }

  // Empty when the caller does not see the folder, refused when they see it but may not write to it.
  Mono<VisibleNode> folder(Caller caller, long folderId) {
    return nodes.visibleItem(caller.companyId(), folderId)
        .filter(visibleItem -> visibleItem.node().isFolder())
        .flatMap(visibleFolder -> grantedOrRefused(visibleFolder.capabilities().canWrite(), visibleFolder));
  }

  Mono<VisibleNode> folderOrNotFound(Caller caller, long folderId) {
    return folder(caller, folderId)
        .switchIfEmpty(refused(ProblemCondition.ITEM_NOT_FOUND));
  }

  Mono<Void> heldLiveFolder(Caller caller, long folderId) {
    return confirmedOr(nodes.holdLiveFolder(caller.companyId(), folderId), ProblemCondition.ITEM_NOT_FOUND);
  }

  Mono<Void> heldFolderNamedInTheBody(Caller caller, long folderId) {
    return nodes.holdLiveFolder(caller.companyId(), folderId)
        .filter(Boolean::booleanValue)
        .switchIfEmpty(NewFolderReference.refused(folderId))
        .then();
  }

  Mono<Long> root(Caller caller) {
    return nodes.rootPermission(caller.companyId())
        .switchIfEmpty(missingRoot())
        .flatMap(WritableFolders::rootIdOrRefused);
  }

  private static Mono<Long> rootIdOrRefused(RootPermission permissionOnTheRoot) {
    return grantedOrRefused(permissionOnTheRoot.canWrite(), permissionOnTheRoot.nodeId());
  }
}

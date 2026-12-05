package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class FolderTreeService {

  private final NodeRepository nodes;
  private final int folderLimit;

  FolderTreeService(NodeRepository nodes, TreeProperties properties) {
    this.nodes = nodes;
    this.folderLimit = properties.folderLimit();
  }

  @Transactional(readOnly = true)
  Mono<BoundedTree> treeBelow(Caller caller, long folderId, int depth) {
    Mono<Void> folderIsListable = nodes.isListableFolder(caller.companyId(), folderId)
        .filter(Boolean::booleanValue)
        .switchIfEmpty(Mono.error(() -> new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND)))
        .then();

    // One folder over the limit is sought, so a search the limit cut is told apart from a tree of exactly the limit.
    int oneOverTheLimit = folderLimit + 1;
    Mono<List<BranchFolder>> foldersFound = Mono.defer(
        () -> nodes.listableFoldersBelow(caller.companyId(), folderId, depth, oneOverTheLimit));

    return folderIsListable
        .then(foldersFound)
        .map(folders -> BoundedTree.ofWholeLevels(folderId, folders, folderLimit));
  }
}

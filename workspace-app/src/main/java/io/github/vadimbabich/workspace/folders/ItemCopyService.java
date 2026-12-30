package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Nodes.idOf;
import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class ItemCopyService {

  private static final String BYTES_OF_A_VERSION = "version_company_id_blob_id_fkey";

  private final NodeRepository nodes;
  private final VersionRepository versions;
  private final ItemService items;
  private final WritableFolders writableFolders;
  private final TagService tags;

  ItemCopyService(
      NodeRepository nodes, VersionRepository versions, ItemService items, WritableFolders writableFolders,
      TagService tags) {
    this.nodes = nodes;
    this.versions = versions;
    this.items = items;
    this.writableFolders = writableFolders;
    this.tags = tags;
  }

  // The folder's row is held as a creation holds it, so a trash of that folder and the copy never miss each other.
  // The source is not held: a copy reads it and changes nothing of it.
  @Transactional
  Mono<ReadItem> copy(Caller caller, long fileId, RequestedCopy requested) {
    long folderId = requested.folderId();

    return readableFile(caller, fileId)
        .delayUntil(_ -> writableFolder(caller, folderId))
        .delayUntil(_ -> writableFolders.heldFolderNamedInTheBody(caller, folderId))
        .flatMap(sourceFile -> copied(caller, sourceFile, requested))
        .delayUntil(_ -> stillReadableFile(caller, fileId))
        .delayUntil(_ -> stillWritableFolder(caller, folderId))
        .flatMap(copyId -> items.itemById(caller, copyId));
  }

  private Mono<Node> readableFile(Caller caller, long fileId) {
    return items.itemById(caller, fileId)
        .map(ReadItem::visibleNode)
        .flatMap(visibleItem -> grantedOrRefused(visibleItem.capabilities().canRead(), visibleItem.node()))
        .flatMap(ItemCopyService::fileOrRefused);
  }

  private static Mono<Node> fileOrRefused(Node item) {
    if (item.isFolder()) {
      return refused(ProblemCondition.COPY_OF_A_FOLDER);
    }

    return Mono.just(item);
  }

  private Mono<VisibleNode> writableFolder(Caller caller, long folderId) {
    return writableFolders.folder(caller, folderId)
        .switchIfEmpty(NewFolderReference.refused(folderId));
  }

  // Not redundant: the insert may wait for another transaction, and only a later statement sees a policy lowered
  // meanwhile.
  private Mono<Node> stillReadableFile(Caller caller, long fileId) {
    return readableFile(caller, fileId);
  }

  private Mono<VisibleNode> stillWritableFolder(Caller caller, long folderId) {
    return writableFolder(caller, folderId);
  }

  private Mono<Long> copied(Caller caller, Node sourceFile, RequestedCopy requested) {
    String name = requested.nameFor(sourceFile.name());
    Mono<Long> insertedCopyId = nodes.insertCopyOf(sourceFile, requested.folderId(), name, caller.sub());

    return NameRefusals.translated(insertedCopyId, requested.folderId(), name)
        .delayUntil(copyId -> givenTheCurrentContentOf(sourceFile, copyId, caller))
        .delayUntil(copyId -> tags.carryOver(caller, idOf(sourceFile), copyId));
  }

  // Nothing for a file without a version, which only a writer in SQL leaves behind.
  private Mono<Void> givenTheCurrentContentOf(Node sourceFile, long copyId, Caller caller) {
    return versions.currentOf(sourceFile.companyId(), idOf(sourceFile))
        .flatMap(currentVersion -> versions.add(currentVersion.sharedWith(copyId, caller.sub())))
        .onErrorMap(ItemCopyService::isDeletionOfTheBytes, ItemCopyService::missingSource);
  }

  // The source was purged for good, and its bytes with it, while the copy was made.
  private static boolean isDeletionOfTheBytes(Throwable failure) {
    return failure instanceof DataIntegrityViolationException violation
        && BYTES_OF_A_VERSION.equals(NameRefusals.constraintBrokenBy(violation));
  }

  private static ProblemConditionException missingSource(Throwable violation) {
    return new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND, violation);
  }
}

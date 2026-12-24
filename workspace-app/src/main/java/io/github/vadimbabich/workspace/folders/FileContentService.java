package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.store.StoredContent;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// No transaction is open while bytes travel, so everything the first step finds is checked again by the second.
@Service
class FileContentService {

  private final NodeRepository nodes;
  private final BlobRepository blobs;
  private final VersionRepository versions;
  private final ItemService items;
  private final WritableFolders writableFolders;
  private final LiveItems liveItems;

  FileContentService(
      NodeRepository nodes, BlobRepository blobs, VersionRepository versions, ItemService items,
      WritableFolders writableFolders, LiveItems liveItems) {
    this.nodes = nodes;
    this.blobs = blobs;
    this.versions = versions;
    this.items = items;
    this.writableFolders = writableFolders;
    this.liveItems = liveItems;
  }

  /** Refuses, before any byte is read, an upload that would be refused after the last one. */
  @Transactional(readOnly = true)
  Mono<Void> admitFile(Caller caller, long folderId, ItemName name) {
    return writableFolders.folderOrNotFound(caller, folderId)
        .flatMap(_ -> nodes.visibleChildNamed(caller.companyId(), folderId, name.text()))
        .flatMap(_ -> Mono.error(() -> new NameTakenException(folderId, name.text(), null)));
  }

  @Transactional
  Mono<ReadItem> addFile(Caller caller, long folderId, ItemName name, StoredContent content) {
    return writableFolders.folderOrNotFound(caller, folderId)
        .then(Mono.defer(() -> writableFolders.heldLiveFolder(caller, folderId)))
        .then(Mono.defer(() -> insertedFile(caller, folderId, name, content)))
        .delayUntil(fileId -> addedVersion(caller, fileId, content))
        .delayUntil(_ -> writableFolders.folderOrNotFound(caller, folderId))
        .flatMap(fileId -> items.itemById(caller, fileId));
  }

  @Transactional(readOnly = true)
  Mono<String> admitVersion(Caller caller, long fileId, ContentPrecondition precondition) {
    return writableCurrentFile(caller, fileId, precondition)
        .map(currentFile -> currentFile.visibleNode().node().name());
  }

  // The file's row is held before its current version is read, so of two uploads the second sees the first.
  @Transactional
  Mono<VersionEntry> addVersion(
      Caller caller, long fileId, ContentPrecondition precondition, StoredContent content) {
    return liveItems.heldLiveItem(caller, fileId)
        .then(Mono.defer(() -> writableCurrentFile(caller, fileId, precondition)))
        .then(Mono.defer(() -> addedVersion(caller, fileId, content)))
        .then(Mono.defer(() -> newestVersionOf(caller, fileId)));
  }

  private Mono<ReadItem> writableCurrentFile(Caller caller, long fileId, ContentPrecondition precondition) {
    return items.itemById(caller, fileId)
        .delayUntil(currentItem -> writableFileOrRefused(currentItem.visibleNode()))
        .filter(currentFile -> precondition.holdsFor(currentFile.currentVersionId()))
        .switchIfEmpty(refused(ProblemCondition.PRECONDITION_FAILED));
  }

  private static Mono<VisibleNode> writableFileOrRefused(VisibleNode visibleItem) {
    if (visibleItem.node().isFolder()) {
      return refused(ProblemCondition.ITEM_NOT_FOUND);
    }

    return grantedOrRefused(visibleItem.capabilities().canWrite(), visibleItem);
  }

  private Mono<VersionEntry> newestVersionOf(Caller caller, long fileId) {
    return versions.newestFirst(caller.companyId(), fileId, PageRequest.of(0, 1))
        .map(newest -> newest.getContent().getFirst());
  }

  private Mono<Long> insertedFile(Caller caller, long folderId, ItemName name, StoredContent content) {
    Mono<Long> insertedFileId = nodes.insertFile(caller.companyId(), folderId, name, content, caller.sub());

    return NameRefusals.translated(insertedFileId, folderId, name.text());
  }

  private Mono<Void> addedVersion(Caller caller, long fileId, StoredContent content) {
    Blob newBlob = Blob.newBlob(caller.companyId(), content.storageKey(), content.sha256(), content.storedEtag());
    short mediaKind = StoredMediaKinds.codeOf(content.type().mediaKind());

    return blobs.add(newBlob)
        .map(blobId -> Version.newVersion(
            caller.companyId(), fileId, blobId, content.sizeBytes(), content.type().contentType(), mediaKind,
            caller.sub()))
        .flatMap(versions::add);
  }
}

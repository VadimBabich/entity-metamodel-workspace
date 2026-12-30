package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.MissingReferencedItemException;
import reactor.core.publisher.Mono;

// A patch names two items, so the refusal says which one is missing.
final class NewFolderReference {

  private static final String MEMBER = "/parentId";

  private NewFolderReference() {
  }

  static <T> Mono<T> refused(long folderId) {
    return Mono.error(() -> MissingReferencedItemException.at(MEMBER, folderId));
  }

  static MissingReferencedItemException malformed() {
    return MissingReferencedItemException.malformedAt(MEMBER);
  }
}

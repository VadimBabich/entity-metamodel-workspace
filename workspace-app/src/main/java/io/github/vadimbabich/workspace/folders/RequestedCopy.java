package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.NewCopy;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.util.Optional;

record RequestedCopy(long folderId, Optional<ItemName> newName) {

  static RequestedCopy of(NewCopy newCopy) {
    long storedFolderId = WireIdentifiers.storedIdOf(newCopy.getParentId(), NewFolderReference::malformed);
    Optional<ItemName> newName = Optional.ofNullable(newCopy.getName()).map(ItemName::new);

    return new RequestedCopy(storedFolderId, newName);
  }

  String nameFor(String sourceName) {
    return newName.map(ItemName::text).orElse(sourceName);
  }
}

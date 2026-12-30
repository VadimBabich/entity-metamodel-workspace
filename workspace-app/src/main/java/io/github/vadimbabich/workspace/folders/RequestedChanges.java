package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.ItemChanges;
import io.github.vadimbabich.workspace.folders.Destination.InFolder;
import io.github.vadimbabich.workspace.folders.Destination.AtTopLevel;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.Optional;

// A member the patch leaves out changes nothing, so one of the two is required.
record RequestedChanges(Optional<ItemName> newName, Optional<Destination> destination) {

  RequestedChanges {
    if (newName.isEmpty() && destination.isEmpty()) {
      throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    }
  }

  static RequestedChanges of(ItemChanges patch) {
    Optional<ItemName> newName = Optional.ofNullable(patch.getName()).map(ItemName::new);

    return new RequestedChanges(newName, destinationIn(patch));
  }

  private static Optional<Destination> destinationIn(ItemChanges patch) {
    if (!patch.getParentId().isPresent()) {
      return Optional.empty();
    }

    String newFolderId = patch.getParentId().get();

    if (newFolderId == null) {
      return Optional.of(new AtTopLevel());
    }

    long storedFolderId = storedIdOf(newFolderId);

    return Optional.of(new InFolder(storedFolderId));
  }

  private static long storedIdOf(String newFolderId) {
    return WireIdentifiers.storedIdOf(newFolderId, NewFolderReference::malformed);
  }
}

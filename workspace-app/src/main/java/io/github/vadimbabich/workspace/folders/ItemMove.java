package io.github.vadimbabich.workspace.folders;

import java.util.Optional;

record ItemMove(Destination destination, Optional<ItemName> newName, ItemPrecondition expectation) {
}

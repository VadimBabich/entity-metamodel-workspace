package io.github.vadimbabich.workspace.folders;

import java.util.Optional;

record ReadItem(VisibleNode visibleNode, Optional<Long> shownParentId, Optional<Long> currentVersionId) {
}

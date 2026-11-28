package io.github.vadimbabich.workspace.folders;

import java.util.List;
import java.util.Optional;

// The top level's parent is the company's root, whose id is not part of the API, so it shows none.
record VisibleNodePage(List<VisibleNode> nodes, Optional<String> nextCursor, Optional<Long> parentIdShown) {
}

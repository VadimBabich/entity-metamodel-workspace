package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.NodePermission;
import java.util.Optional;

record VisibleNode(Node node, NodePermission permission, Optional<ActorName> creator, Optional<ActorName> modifier) {
}

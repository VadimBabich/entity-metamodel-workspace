package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.NodePermission;

record VisibleNode(Node node, NodePermission permission) {
}

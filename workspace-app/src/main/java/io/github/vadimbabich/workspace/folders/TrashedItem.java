package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.RestorePermission;

record TrashedItem(Node node, RestorePermission permission) {
}

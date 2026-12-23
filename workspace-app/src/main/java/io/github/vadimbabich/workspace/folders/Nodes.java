package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Node;
import java.util.Objects;

final class Nodes {

  private Nodes() {
  }

  static long idOf(Node storedNode) {
    return Objects.requireNonNull(storedNode.id());
  }
}

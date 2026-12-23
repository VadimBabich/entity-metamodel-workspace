package io.github.vadimbabich.workspace.folders;

sealed interface Destination {

  record InFolder(long folderId) implements Destination {
  }

  record AtTopLevel() implements Destination {
  }
}

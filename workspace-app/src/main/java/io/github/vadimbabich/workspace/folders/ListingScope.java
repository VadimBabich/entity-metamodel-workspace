package io.github.vadimbabich.workspace.folders;

sealed interface ListingScope {

  record TopLevel() implements ListingScope {
  }

  record ChildrenOf(long folderId) implements ListingScope {
  }

  record SubtreeOf(long folderId) implements ListingScope {
  }

  record SharedWithTheCaller() implements ListingScope {
  }

  record TrashOfTheCaller() implements ListingScope {
  }
}

package io.github.vadimbabich.workspace.folders;

enum FolderContent {

  REFUSES_THE_REMOVAL,
  GOES_WITH_THE_FOLDER;

  static FolderContent asForced(boolean force) {
    if (force) {
      return GOES_WITH_THE_FOLDER;
    }

    return REFUSES_THE_REMOVAL;
  }
}

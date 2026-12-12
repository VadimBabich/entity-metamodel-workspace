package io.github.vadimbabich.workspace.folders;

final class NameTakenException extends RuntimeException {

  private final long folderId;
  private final transient ItemName name;

  NameTakenException(long folderId, ItemName name, Throwable uniqueViolation) {
    super("a live item of the folder already has the name", uniqueViolation);
    this.folderId = folderId;
    this.name = name;
  }

  long folderId() {
    return folderId;
  }

  ItemName name() {
    return name;
  }
}

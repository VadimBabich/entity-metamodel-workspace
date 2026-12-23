package io.github.vadimbabich.workspace.folders;

final class NameTakenException extends RuntimeException {

  private final long folderId;
  private final String name;

  NameTakenException(long folderId, String name, Throwable uniqueViolation) {
    super("a live item of the folder already has the name", uniqueViolation);
    this.folderId = folderId;
    this.name = name;
  }

  long folderId() {
    return folderId;
  }

  String name() {
    return name;
  }
}

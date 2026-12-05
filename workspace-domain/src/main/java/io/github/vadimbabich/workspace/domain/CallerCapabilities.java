package io.github.vadimbabich.workspace.domain;

public interface CallerCapabilities {

  Boolean canList();

  Boolean canRead();

  Boolean canWrite();

  Boolean canDelete();

  Boolean canAssign();
}

package io.github.vadimbabich.workspace.store;

public final class DeletionRefusedException extends RuntimeException {

  public DeletionRefusedException(Throwable refusal) {
    super(refusal);
  }
}

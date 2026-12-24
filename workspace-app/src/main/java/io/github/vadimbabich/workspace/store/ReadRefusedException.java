package io.github.vadimbabich.workspace.store;

public final class ReadRefusedException extends RuntimeException {

  public ReadRefusedException(Throwable refusal) {
    super(refusal);
  }
}

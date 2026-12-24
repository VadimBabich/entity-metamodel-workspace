package io.github.vadimbabich.workspace.thumbnails;

public final class ThumbnailNotDrawnException extends RuntimeException {

  public ThumbnailNotDrawnException(Throwable cause) {
    super("the thumbnail could not be drawn now", cause);
  }
}

package io.github.vadimbabich.workspace.thumbnails;

import org.jspecify.annotations.Nullable;

/** Final: the image gets no thumbnail, however often it is tried. */
public final class ImageRefusedException extends RuntimeException {

  public enum Reason { TOO_MANY_PIXELS, SIDE_TOO_LONG, TOO_MANY_SCANS, UNREADABLE }

  private final Reason reason;

  public ImageRefusedException(Reason reason, @Nullable Throwable cause) {
    super("no thumbnail can be drawn: " + reason, cause);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}

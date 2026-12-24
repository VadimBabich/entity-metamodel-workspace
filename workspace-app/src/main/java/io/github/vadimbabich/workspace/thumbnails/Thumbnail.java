package io.github.vadimbabich.workspace.thumbnails;

/** A PNG, at most the configured edge on its longer side. */
public record Thumbnail(byte[] png, int width, int height) {
}

package io.github.vadimbabich.workspace.store;

/** Part of a stored object, both ends included, as HTTP counts a range. */
public record ByteSpan(long first, long last) {

  public ByteSpan {
    if (first < 0 || last < first) {
      throw new IllegalArgumentException("no bytes lie from " + first + " to " + last);
    }
  }

  public long length() {
    return last - first + 1;
  }
}

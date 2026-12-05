package io.github.vadimbabich.workspace.query;

/** One key and value of an item's user metadata, written {@code key:value}; the first colon ends the key. */
public record MetadataPair(String key, String pairValue) implements Comparable<MetadataPair> {

  private static final String SEPARATOR = ":";

  // The contract's pattern refuses a pair without a colon before a request reaches this, so a missing one is a defect.
  public static MetadataPair parsed(String keyThenValue) {
    int separatorAt = keyThenValue.indexOf(SEPARATOR);

    if (separatorAt < 0) {
      throw new IllegalArgumentException("a metadata pair is written key:value");
    }

    String key = keyThenValue.substring(0, separatorAt);
    String pairValue = keyThenValue.substring(separatorAt + SEPARATOR.length());

    return new MetadataPair(key, pairValue);
  }

  public String keyThenValue() {
    return key + SEPARATOR + pairValue;
  }

  @Override
  public int compareTo(MetadataPair other) {
    return keyThenValue().compareTo(other.keyThenValue());
  }
}

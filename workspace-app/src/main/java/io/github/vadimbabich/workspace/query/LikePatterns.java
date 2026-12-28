package io.github.vadimbabich.workspace.query;

final class LikePatterns {

  private LikePatterns() {
  }

  // The backslash is escaped first: escaped after them, the backslashes just put before % and _ would be doubled.
  static String prefixOf(String literalPrefix) {
    String escapedPrefix = literalPrefix
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_");

    return escapedPrefix + "%";
  }
}

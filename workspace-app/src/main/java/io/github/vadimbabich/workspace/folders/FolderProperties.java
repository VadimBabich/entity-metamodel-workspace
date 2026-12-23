package io.github.vadimbabich.workspace.folders;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// A top-level folder is at depth 1. The ceiling is the cost of a subtree read, measured at about 0.1 s for a chain
// of 100 folders and 1.5 s for 250.
@ConfigurationProperties(FolderProperties.PREFIX)
record FolderProperties(@DefaultValue("100") int greatestDepth) {

  static final String PREFIX = "workspace.folders";

  private static final int DEEPEST_A_SUBTREE_READ_STAYS_QUICK_AT = 100;

  FolderProperties {
    if (greatestDepth < 1 || greatestDepth > DEEPEST_A_SUBTREE_READ_STAYS_QUICK_AT) {
      String brokenRule = PREFIX + ".greatest-depth must be between 1 and %d, but is %d";

      throw new IllegalStateException(brokenRule.formatted(DEEPEST_A_SUBTREE_READ_STAYS_QUICK_AT, greatestDepth));
    }
  }

  boolean admitsFolderIn(int parentDepth, int levelsInside) {
    int depthOfTheFolder = parentDepth + 1;
    int depthOfTheDeepestFolderInside = depthOfTheFolder + levelsInside;

    return depthOfTheDeepestFolderInside <= greatestDepth;
  }
}

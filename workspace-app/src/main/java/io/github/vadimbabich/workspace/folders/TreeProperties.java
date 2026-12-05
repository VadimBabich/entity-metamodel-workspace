package io.github.vadimbabich.workspace.folders;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("workspace.tree")
record TreeProperties(@DefaultValue("1000") int folderLimit) {

  TreeProperties {
    if (folderLimit < 1) {
      throw new IllegalStateException("workspace.tree.folder-limit must be at least 1, but is " + folderLimit);
    }
  }
}

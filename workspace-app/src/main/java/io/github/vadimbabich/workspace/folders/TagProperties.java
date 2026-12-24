package io.github.vadimbabich.workspace.folders;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(TagProperties.PREFIX)
record TagProperties(
    @DefaultValue("64") int nameLength,
    @DefaultValue("20") int perItem,
    @DefaultValue("10000") int perCompany) {

  static final String PREFIX = "workspace.tags";

  private static final int LONGEST_NAME_THE_CONTRACT_TAKES = 255;
  private static final int MOST_TAGS_ONE_REPLACEMENT_SENDS = 100;

  TagProperties {
    requireBetween("name-length", nameLength, LONGEST_NAME_THE_CONTRACT_TAKES);
    requireBetween("per-item", perItem, MOST_TAGS_ONE_REPLACEMENT_SENDS);
    requireBetween("per-company", perCompany, Integer.MAX_VALUE);
  }

  private static void requireBetween(String setting, int limit, int greatest) {
    if (limit < 1 || limit > greatest) {
      throw new IllegalStateException(
          PREFIX + "." + setting + " must be between 1 and " + greatest + ", but is " + limit);
    }
  }
}

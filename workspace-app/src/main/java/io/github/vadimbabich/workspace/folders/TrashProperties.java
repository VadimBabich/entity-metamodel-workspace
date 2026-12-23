package io.github.vadimbabich.workspace.folders;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// The limit is per company and run, so one company's backlog does not hold up the others.
@ConfigurationProperties(TrashProperties.PREFIX)
record TrashProperties(@DefaultValue("30d") Duration retention, @DefaultValue("100") int purgesPerRun) {

  static final String PREFIX = "workspace.trash";

  TrashProperties {
    if (!retention.isPositive()) {
      throw new IllegalStateException(PREFIX + ".retention must be longer than nothing, but is " + retention);
    }

    if (purgesPerRun < 1) {
      throw new IllegalStateException(PREFIX + ".purges-per-run must be at least 1, but is " + purgesPerRun);
    }
  }
}

package io.github.vadimbabich.workspace.store;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// Switch the sweep off after restoring a database from a backup: objects newer than the backup look unnamed and would be
// deleted. The grace period must exceed the longest upload and the time between two backups.
@ConfigurationProperties(OrphanSweepProperties.PREFIX)
record OrphanSweepProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("7d") Duration gracePeriod,
    @DefaultValue("1000") int deletionsPerRun,
    @DefaultValue("50000") int rowsCheckedPerRun) {

  static final String PREFIX = "workspace.sweep";

  OrphanSweepProperties {
    if (!gracePeriod.isPositive()) {
      throw new IllegalStateException(PREFIX + ".grace-period must be longer than nothing, but is " + gracePeriod);
    }

    if (deletionsPerRun < 1) {
      throw new IllegalStateException(PREFIX + ".deletions-per-run must be at least 1, but is " + deletionsPerRun);
    }

    if (rowsCheckedPerRun < 1) {
      throw new IllegalStateException(
          PREFIX + ".rows-checked-per-run must be at least 1, but is " + rowsCheckedPerRun);
    }
  }
}

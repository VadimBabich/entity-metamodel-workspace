package io.github.vadimbabich.workspace.audit;

import java.time.Period;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// Whole months only: the trail loses its records a month at a time.
@ConfigurationProperties(AuditProperties.PREFIX)
record AuditProperties(@DefaultValue("12m") Period retention) {

  static final String PREFIX = "workspace.audit";

  AuditProperties {
    if (retention.getDays() != 0 || retention.toTotalMonths() < 1) {
      throw new IllegalStateException(
          PREFIX + ".retention must be a number of whole months, at least 1, such as 12m, but is " + retention);
    }
  }
}

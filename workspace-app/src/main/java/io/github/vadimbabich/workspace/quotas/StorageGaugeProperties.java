package io.github.vadimbabich.workspace.quotas;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// Each labelled company adds three series to every scrape, so above the count only totals are shown.
@ConfigurationProperties(StorageGaugeProperties.PREFIX)
record StorageGaugeProperties(Duration interval, @DefaultValue("10") int labelledCompanies) {

  static final String PREFIX = "workspace.quota.gauges";

  StorageGaugeProperties {
    if (!interval.isPositive()) {
      throw new IllegalStateException(PREFIX + ".interval must be longer than nothing, but is " + interval);
    }

    if (labelledCompanies < 0) {
      throw new IllegalStateException(PREFIX + ".labelled-companies must not be negative, but is " + labelledCompanies);
    }
  }
}

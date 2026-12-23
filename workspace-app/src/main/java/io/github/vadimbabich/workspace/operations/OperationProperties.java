package io.github.vadimbabich.workspace.operations;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(OperationProperties.PREFIX)
record OperationProperties(@DefaultValue("7d") Duration retention) {

  static final String PREFIX = "workspace.operations";

  OperationProperties {
    if (!retention.isPositive()) {
      throw new IllegalStateException(PREFIX + ".retention must be longer than nothing, but is " + retention);
    }
  }
}

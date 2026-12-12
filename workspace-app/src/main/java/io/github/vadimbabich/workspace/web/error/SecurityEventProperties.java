package io.github.vadimbabich.workspace.web.error;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(SecurityEventProperties.PREFIX)
record SecurityEventProperties(@DefaultValue("10") int unauthenticatedLinesPerMinute) {

  static final String PREFIX = "workspace.security-events";

  SecurityEventProperties {
    if (unauthenticatedLinesPerMinute < 1) {
      throw new IllegalStateException("%s.unauthenticated-lines-per-minute must be at least 1, but it is %d"
          .formatted(PREFIX, unauthenticatedLinesPerMinute));
    }
  }
}

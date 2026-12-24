package io.github.vadimbabich.workspace.store;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * What one upload may be. The idle timeout also runs while the store takes its time, so it must be longer than the
 * store's own.
 */
@ConfigurationProperties(UploadProperties.PREFIX)
record UploadProperties(
    @DefaultValue("100MB") DataSize maxSize,
    @DefaultValue("30s") Duration idleTimeout,
    @DefaultValue("15m") Duration timeLimit) {

  static final String PREFIX = "workspace.uploads";

  UploadProperties {
    if (maxSize.toBytes() < 1) {
      throw new IllegalStateException(PREFIX + ".max-size must be at least one byte, but is " + maxSize);
    }

    if (!idleTimeout.isPositive()) {
      throw new IllegalStateException(PREFIX + ".idle-timeout must be longer than nothing, but is " + idleTimeout);
    }

    if (!timeLimit.isPositive()) {
      throw new IllegalStateException(PREFIX + ".time-limit must be longer than nothing, but is " + timeLimit);
    }
  }
}

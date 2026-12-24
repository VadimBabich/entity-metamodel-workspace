package io.github.vadimbabich.workspace.store;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The bucket must exist. The call timeout does not cover a transfer, which lasts as long as its client; the idle
 * timeout ends one that stalls in either direction.
 */
@ConfigurationProperties(StoreProperties.PREFIX)
record StoreProperties(
    URI endpoint,
    String region,
    String bucket,
    String accessKey,
    String secretKey,
    @DefaultValue("true") boolean pathStyle,
    @DefaultValue("2s") Duration connectTimeout,
    @DefaultValue("10s") Duration callTimeout,
    @DefaultValue("20s") Duration idleTimeout,
    @DefaultValue("50") int connections,
    @DefaultValue("16") int uploadsAtOnce,
    @DefaultValue("32") int downloadsAtOnce,
    @DefaultValue("5s") Duration retryAfter,
    @DefaultValue("1000") int listingPageSize) {

  static final String PREFIX = "workspace.store";

  StoreProperties {
    requirePositive("uploads-at-once", uploadsAtOnce);
    requirePositive("downloads-at-once", downloadsAtOnce);
    requirePositive("listing-page-size", listingPageSize);

    if (connections <= uploadsAtOnce + downloadsAtOnce) {
      throw new IllegalStateException(PREFIX + ".connections must be more than uploads-at-once and downloads-at-once"
          + " together, but is " + connections);
    }
  }

  private static void requirePositive(String setting, int limit) {
    if (limit < 1) {
      throw new IllegalStateException(PREFIX + "." + setting + " must be at least 1, but is " + limit);
    }
  }

  // The generated form would print the secret key.
  @Override
  public String toString() {
    return "StoreProperties[endpoint=" + endpoint + ", bucket=" + bucket + "]";
  }
}

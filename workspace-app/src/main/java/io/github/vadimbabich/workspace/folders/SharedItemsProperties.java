package io.github.vadimbabich.workspace.folders;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(SharedItemsProperties.PREFIX)
record SharedItemsProperties(
    @DefaultValue("1") int readsPerCaller,
    @DefaultValue("3") int readsPerInstance,
    @DefaultValue("2s") Duration retryAfter,
    @DefaultValue("70s") Duration readTimeout) implements ReadLimitProperties {

  static final String PREFIX = "workspace.shared-items";

  SharedItemsProperties {
    ReadLimitProperties.requireUsable(PREFIX, readsPerCaller, readsPerInstance, retryAfter, readTimeout);
  }
}

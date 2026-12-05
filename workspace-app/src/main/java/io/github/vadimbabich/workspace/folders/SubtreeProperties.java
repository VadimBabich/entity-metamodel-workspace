package io.github.vadimbabich.workspace.folders;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("workspace.subtree")
record SubtreeProperties(
    @DefaultValue("1") int readsPerCaller,
    @DefaultValue("3") int readsPerInstance,
    @DefaultValue("2s") Duration retryAfter,
    @DefaultValue("70s") Duration readTimeout) {

  // Retry-After states whole seconds, so a shorter wait would reach the client as "Retry-After: 0".
  private static final Duration SHORTEST_RETRY_AFTER = Duration.ofSeconds(1);

  SubtreeProperties {
    if (readsPerCaller < 1) {
      throw new IllegalStateException(
          "workspace.subtree.reads-per-caller must be at least 1, but it is " + readsPerCaller);
    }

    if (readsPerInstance < readsPerCaller) {
      throw new IllegalStateException(
          "workspace.subtree.reads-per-instance must be at least reads-per-caller, but they are "
              + readsPerInstance + " and " + readsPerCaller);
    }

    if (retryAfter.compareTo(SHORTEST_RETRY_AFTER) < 0) {
      throw new IllegalStateException(
          "workspace.subtree.retry-after must be at least " + SHORTEST_RETRY_AFTER.toSeconds() + "s, but it is "
              + retryAfter);
    }

    if (!readTimeout.isPositive()) {
      throw new IllegalStateException(
          "workspace.subtree.read-timeout must be longer than zero, but it is " + readTimeout);
    }
  }
}

package io.github.vadimbabich.workspace.folders;

import java.time.Duration;

interface ReadLimitProperties {

  // Retry-After states whole seconds, so a shorter wait would reach the client as "Retry-After: 0".
  Duration SHORTEST_RETRY_AFTER = Duration.ofSeconds(1);

  int readsPerCaller();

  int readsPerInstance();

  Duration retryAfter();

  Duration readTimeout();

  static void requireUsable(
      String propertyPrefix, int readsPerCaller, int readsPerInstance, Duration retryAfter, Duration readTimeout) {
    if (readsPerCaller < 1) {
      throw new IllegalStateException("%s.reads-per-caller must be at least 1, but it is %d"
          .formatted(propertyPrefix, readsPerCaller));
    }

    if (readsPerInstance < readsPerCaller) {
      throw new IllegalStateException("%s.reads-per-instance must be at least reads-per-caller, but they are %d and %d"
          .formatted(propertyPrefix, readsPerInstance, readsPerCaller));
    }

    if (retryAfter.compareTo(SHORTEST_RETRY_AFTER) < 0) {
      throw new IllegalStateException("%s.retry-after must be at least %ds, but it is %s"
          .formatted(propertyPrefix, SHORTEST_RETRY_AFTER.toSeconds(), retryAfter));
    }

    if (!readTimeout.isPositive()) {
      throw new IllegalStateException("%s.read-timeout must be longer than zero, but it is %s"
          .formatted(propertyPrefix, readTimeout));
    }
  }
}

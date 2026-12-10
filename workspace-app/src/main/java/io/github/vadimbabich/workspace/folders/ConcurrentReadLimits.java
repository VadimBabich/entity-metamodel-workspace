package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

/**
 * Admits the reads of one whole list that may run at once, per caller and per instance, and refuses the next at once.
 * Such a read costs time in proportion to the company, so unbounded they would hold every connection of the pool.
 */
class ConcurrentReadLimits {

  private final int readsPerCaller;
  private final int readsPerInstance;
  private final Duration retryAfter;
  private final Duration readTimeout;
  private final ProblemCondition callerAtLimit;
  private final ProblemCondition instanceAtLimit;

  private final Map<Long, Integer> readsInFlightByCaller = new ConcurrentHashMap<>();
  private final AtomicInteger instanceReadsInFlight = new AtomicInteger();

  ConcurrentReadLimits(
      ReadLimitProperties limits, ProblemCondition callerAtLimit, ProblemCondition instanceAtLimit) {
    this.readsPerCaller = limits.readsPerCaller();
    this.readsPerInstance = limits.readsPerInstance();
    this.retryAfter = limits.retryAfter();
    this.readTimeout = limits.readTimeout();
    this.callerAtLimit = callerAtLimit;
    this.instanceAtLimit = instanceAtLimit;
  }

  // Wrap the read before its transaction begins: a refused read must not have taken a connection.
  <T> Mono<T> admitted(long appUserId, Mono<T> read) {
    return Mono.defer(() -> readOnceAdmitted(appUserId, read));
  }

  int callersWithReadsInFlight() {
    return readsInFlightByCaller.size();
  }

  private <T> Mono<T> readOnceAdmitted(long appUserId, Mono<T> read) {
    if (!tryTakeCallerSlot(appUserId)) {
      return Mono.error(refusal(callerAtLimit));
    }

    if (!tryTakeInstanceSlot()) {
      releaseCallerSlot(appUserId);

      return Mono.error(refusal(instanceAtLimit));
    }

    // cache() keeps the caller's cancellation from the read: the database runs an abandoned statement to its end, so
    // the slot must stay taken until then. Released on cancellation, one caller aborting requests filled the pool.
    return read
        .timeout(readTimeout)
        .doFinally(_ -> releaseBothSlots(appUserId))
        .cache();
  }

  private ProblemConditionException refusal(ProblemCondition condition) {
    return ProblemConditionException.retryableAfter(condition, retryAfter);
  }

  private boolean tryTakeCallerSlot(long appUserId) {
    int callersReads = readsInFlightByCaller.merge(appUserId, 1, Integer::sum);

    if (callersReads > readsPerCaller) {
      releaseCallerSlot(appUserId);

      return false;
    }

    return true;
  }

  private boolean tryTakeInstanceSlot() {
    int instanceReads = instanceReadsInFlight.incrementAndGet();

    if (instanceReads > readsPerInstance) {
      instanceReadsInFlight.decrementAndGet();

      return false;
    }

    return true;
  }

  private void releaseBothSlots(long appUserId) {
    instanceReadsInFlight.decrementAndGet();
    releaseCallerSlot(appUserId);
  }

  private void releaseCallerSlot(long appUserId) {
    readsInFlightByCaller.computeIfPresent(appUserId, ConcurrentReadLimits::oneReadFewer);
  }

  // Null removes the caller's entry, so the map holds only callers with a read in flight.
  private static @Nullable Integer oneReadFewer(Long appUserId, Integer callersReads) {
    if (callersReads <= 1) {
      return null;
    }

    return callersReads - 1;
  }
}

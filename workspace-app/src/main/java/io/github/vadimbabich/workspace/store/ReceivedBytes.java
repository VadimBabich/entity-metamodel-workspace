package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Limits, measures and hashes one upload as its bytes stream to the store, without holding them all in memory. */
final class ReceivedBytes {

  private final long maxBytes;
  private final Duration idleTimeout;
  private final Duration timeLimit;
  private final MessageDigest sha256 = newSha256();
  private final ByteArrayOutputStream firstBytes = new ByteArrayOutputStream();

  private long size;
  private volatile @Nullable Throwable failure;

  ReceivedBytes(long maxBytes, Duration idleTimeout, Duration timeLimit) {
    this.maxBytes = maxBytes;
    this.idleTimeout = idleTimeout;
    this.timeLimit = timeLimit;
  }

  Flux<ByteBuffer> passing(Flux<DataBuffer> body) {
    Mono<Void> endOfTime = Mono.delay(timeLimit)
        .then(Mono.error(TimeoutException::new));

    return body
        .takeUntilOther(endOfTime)
        .timeout(idleTimeout)
        .map(this::received)
        .onErrorMap(TimeoutException.class, _ -> new ProblemConditionException(ProblemCondition.UPLOAD_STALLED))
        .onErrorMap(this::remembered)
        .doOnDiscard(DataBuffer.class, DataBufferUtils::release);
  }

  // The store's client wraps the failure of the bytes in one of its own, which would read as a fault of the store.
  Throwable causeOf(Throwable storeFailure) {
    Throwable failureOfTheBytes = failure;

    if (failureOfTheBytes == null) {
      return storeFailure;
    }

    return failureOfTheBytes;
  }

  long size() {
    return size;
  }

  byte[] firstBytes() {
    return firstBytes.toByteArray();
  }

  /** Ends the digest, so it is asked once. */
  String sha256() {
    return HexFormat.of().formatHex(sha256.digest());
  }

  private Throwable remembered(Throwable failureOfTheBytes) {
    failure = failureOfTheBytes;

    return failureOfTheBytes;
  }

  // Copied to the heap: the store's client keeps a part until it is sent, longer than a pooled buffer may be held.
  private ByteBuffer received(DataBuffer buffer) {
    try {
      byte[] bytes = new byte[buffer.readableByteCount()];

      buffer.read(bytes);
      note(bytes);

      return ByteBuffer.wrap(bytes);
    } finally {
      DataBufferUtils.release(buffer);
    }
  }

  private void note(byte[] bytes) {
    size += bytes.length;

    if (size > maxBytes) {
      throw tooLarge(maxBytes);
    }

    sha256.update(bytes);

    int stillLookedAt = Math.min(bytes.length, DetectedType.BYTES_LOOKED_AT - firstBytes.size());
    firstBytes.write(bytes, 0, stillLookedAt);
  }

  static ProblemConditionException tooLarge(long maxBytes) {
    ProblemConditionException refusal = new ProblemConditionException(ProblemCondition.FILE_TOO_LARGE);

    refusal.getBody().setProperty("maxBytes", maxBytes);

    return refusal;
  }

  private static MessageDigest newSha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException absence) {
      throw new IllegalStateException("every Java platform has SHA-256", absence);
    }
  }
}

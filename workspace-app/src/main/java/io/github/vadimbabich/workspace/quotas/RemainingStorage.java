package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.config.StorageQuotaExceededException;
import io.github.vadimbabich.workspace.config.StorageQuotaExceededException.Scope;
import java.util.Objects;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/** Spares a client the transfer of bytes that cannot fit. The database decides when the version is committed. */
public record RemainingStorage(Allowance company, Allowance user) {

  public void requireRoomFor(long declaredBytes) {
    requireRoom(declaredBytes, OptionalLong.of(declaredBytes));
  }

  /** The refusal names no requested size: more bytes may have followed the ones received. */
  public void requireRoomForReceived(long receivedBytes) {
    requireRoom(receivedBytes, OptionalLong.empty());
  }

  // The company first, as the database charges it first.
  private void requireRoom(long newBytes, OptionalLong requestedBytes) {
    if (company.isPassedBy(newBytes)) {
      throw company.exceeded(Scope.COMPANY, requestedBytes);
    }

    if (user.isPassedBy(newBytes)) {
      throw user.exceeded(Scope.USER, requestedBytes);
    }
  }

  /** A limit lowered later may be below the bytes used. */
  public record Allowance(long limitBytes, long usedBytes) {

    static Allowance of(@Nullable Long ownLimit, long defaultLimit, long usedBytes) {
      long limitBytes = Objects.requireNonNullElse(ownLimit, defaultLimit);

      return new Allowance(limitBytes, usedBytes);
    }

    long remainingBytes() {
      return Math.max(limitBytes - usedBytes, 0);
    }

    private boolean isPassedBy(long newBytes) {
      return newBytes > remainingBytes();
    }

    private StorageQuotaExceededException exceeded(Scope scope, OptionalLong requestedBytes) {
      return new StorageQuotaExceededException(scope, limitBytes, usedBytes, requestedBytes, null);
    }
  }
}

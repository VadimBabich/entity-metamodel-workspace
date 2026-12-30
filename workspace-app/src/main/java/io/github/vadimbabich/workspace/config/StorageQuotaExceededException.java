package io.github.vadimbabich.workspace.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/**
 * New bytes do not fit under the storage limit of the company or of the user who stores them. Not a
 * {@code TransactionException}: Spring does not roll back after a commit that ends with one.
 */
public final class StorageQuotaExceededException extends RuntimeException {

  private final Scope scope;
  private final long limitBytes;
  private final long usedBytes;
  private final OptionalLong requestedBytes;

  /** The requested size is empty when the bytes were cut off before their number was known. */
  public StorageQuotaExceededException(
      Scope scope, long limitBytes, long usedBytes, OptionalLong requestedBytes, @Nullable Throwable refusedCharge) {
    super("the new bytes do not fit under a storage limit", refusedCharge);
    this.scope = scope;
    this.limitBytes = limitBytes;
    this.usedBytes = usedBytes;
    this.requestedBytes = requestedBytes;
  }

  public Scope scope() {
    return scope;
  }

  public long limitBytes() {
    return limitBytes;
  }

  public long usedBytes() {
    return usedBytes;
  }

  public OptionalLong requestedBytes() {
    return requestedBytes;
  }

  public enum Scope {
    @JsonProperty("company") COMPANY,
    @JsonProperty("user") USER
  }
}

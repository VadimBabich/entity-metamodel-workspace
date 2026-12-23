package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Turns stored keys into the contract's opaque ids and back. Clients may not rely on the decimal form. */
public final class WireIdentifiers {

  // Not redundant: Long.parseLong alone accepts a leading '+', leading zeros and non-ASCII digits, which would give one
  // item several ids.
  private static final Pattern CANONICAL_DECIMAL = Pattern.compile("[1-9]\\d{0,18}");

  private WireIdentifiers() {
  }

  public static String wireFormOf(long storedId) {
    return Long.toString(storedId);
  }

  /** Refuses an id that names no stored key as a missing item. */
  public static long storedIdOf(String wireId) {
    return storedIdOf(wireId, () -> new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND));
  }

  /** As {@link #storedIdOf(String)}, with the given refusal. */
  public static long storedIdOf(String wireId, Supplier<ProblemConditionException> missing) {
    if (!CANONICAL_DECIMAL.matcher(wireId).matches()) {
      throw missing.get();
    }

    try {
      return Long.parseLong(wireId);
    } catch (NumberFormatException _) {
      throw missing.get();
    }
  }
}

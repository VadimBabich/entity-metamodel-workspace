package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.regex.Pattern;

/**
 * The one place a stored key becomes the opaque id the contract carries, and back. Today the id is the key's canonical
 * decimal text; clients may not rely on that.
 */
public final class WireIdentifiers {

  // Not redundant: Long.parseLong alone accepts a leading '+', leading zeros and non-ASCII digits, which would give one
  // item several ids.
  private static final Pattern CANONICAL_DECIMAL = Pattern.compile("[1-9]\\d{0,18}");

  private WireIdentifiers() {
  }

  public static String wireFormOf(long storedId) {
    return Long.toString(storedId);
  }

  /** An id that names no stored key is refused as a missing item. */
  public static long storedIdOf(String wireId) {
    if (!CANONICAL_DECIMAL.matcher(wireId).matches()) {
      throw new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND);
    }

    try {
      return Long.parseLong(wireId);
    } catch (NumberFormatException _) {
      throw new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND);
    }
  }
}

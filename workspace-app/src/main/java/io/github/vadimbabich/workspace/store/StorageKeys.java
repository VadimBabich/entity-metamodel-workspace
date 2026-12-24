package io.github.vadimbabich.workspace.store;

import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Object keys: the company's id, a slash, a random UUID. */
public final class StorageKeys {

  private static final Pattern OWN_FORMAT = Pattern.compile(
      "([1-9][0-9]{0,18})/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

  private StorageKeys() {
  }

  // The company first, so that its objects can be found and counted by prefix.
  public static String newKeyOf(long companyId) {
    return companyId + "/" + UUID.randomUUID();
  }

  /** Empty for a key the application did not make. */
  public static OptionalLong companyOf(String storageKey) {
    Matcher ownKey = OWN_FORMAT.matcher(storageKey);

    if (!ownKey.matches()) {
      return OptionalLong.empty();
    }

    try {
      long companyId = Long.parseLong(ownKey.group(1));
      return OptionalLong.of(companyId);
    } catch (NumberFormatException _) {
      return OptionalLong.empty();
    }
  }
}

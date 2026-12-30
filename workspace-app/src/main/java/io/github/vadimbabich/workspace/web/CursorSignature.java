package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Signs the cursors of every list with one key, and binds each to its query by a keyed hash, so that neither the caller
 * nor the query can be read from a cursor.
 */
@Component
public class CursorSignature {

  public static final int BINDING_BYTES = 16;

  private static final String MAC_ALGORITHM = "HmacSHA256";
  private static final int MINIMUM_KEY_BYTES = 32;
  private static final int SIGNATURE_BYTES = 32;

  private final SecretKeySpec signingKey;

  public CursorSignature(ListingProperties properties) {
    String configuredKey = properties.cursorKey();

    if (configuredKey == null || configuredKey.isBlank()) {
      throw new IllegalStateException("workspace.listing.cursor-key is not set; give each deployment its own key");
    }

    byte[] keyBytes = configuredKey.getBytes(StandardCharsets.UTF_8);

    if (keyBytes.length < MINIMUM_KEY_BYTES) {
      throw new IllegalStateException(
          "workspace.listing.cursor-key must be at least " + MINIMUM_KEY_BYTES + " bytes");
    }

    this.signingKey = new SecretKeySpec(keyBytes, MAC_ALGORITHM);
  }

  public String signed(byte[] payload) {
    byte[] signedPayload = ByteBuffer.allocate(payload.length + SIGNATURE_BYTES)
        .put(payload)
        .put(macOf(payload))
        .array();

    return Base64.getUrlEncoder().withoutPadding().encodeToString(signedPayload);
  }

  /** Refuses a cursor that was not signed here, and by its length one of another kind of list. */
  public byte[] verifiedPayloadOf(String cursor, int payloadBytes) {
    byte[] signedPayload = decodedCursor(cursor);

    if (signedPayload.length != payloadBytes + SIGNATURE_BYTES) {
      throw invalidCursor();
    }

    byte[] payload = Arrays.copyOfRange(signedPayload, 0, payloadBytes);
    byte[] signature = Arrays.copyOfRange(signedPayload, payloadBytes, signedPayload.length);

    if (!MessageDigest.isEqual(signature, macOf(payload))) {
      throw invalidCursor();
    }

    return payload;
  }

  /** The description begins with the kind of list, so no two kinds share a binding. */
  public byte[] bindingOf(String queryDescription) {
    byte[] fullBinding = macOf(queryDescription.getBytes(StandardCharsets.UTF_8));

    return Arrays.copyOf(fullBinding, BINDING_BYTES);
  }

  public void requireBinding(byte[] binding, String queryDescription) {
    if (!MessageDigest.isEqual(binding, bindingOf(queryDescription))) {
      throw new ProblemConditionException(ProblemCondition.CURSOR_OF_ANOTHER_QUERY);
    }
  }

  public static ProblemConditionException invalidCursor() {
    return new ProblemConditionException(ProblemCondition.INVALID_CURSOR);
  }

  private static byte[] decodedCursor(String cursor) {
    try {
      return Base64.getUrlDecoder().decode(cursor);
    } catch (IllegalArgumentException _) {
      throw invalidCursor();
    }
  }

  private byte[] macOf(byte[] message) {
    try {
      Mac mac = Mac.getInstance(MAC_ALGORITHM);
      mac.init(signingKey);

      return mac.doFinal(message);
    } catch (GeneralSecurityException unavailable) {
      throw new IllegalStateException(MAC_ALGORITHM + " is unavailable", unavailable);
    }
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SharedWithTheCaller;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.folders.ListingScope.TrashOfTheCaller;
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

// A cursor carries the anchor item and a keyed hash of its query, so neither the caller nor the folder can be
// read from it.
@Component
class ListingCursors {

  private static final byte FORMAT_VERSION = 1;
  private static final String MAC_ALGORITHM = "HmacSHA256";
  private static final int MINIMUM_KEY_BYTES = 32;
  private static final int BINDING_BYTES = 16;
  private static final int SIGNATURE_BYTES = 32;
  private static final int PAYLOAD_BYTES = Byte.BYTES + Long.BYTES + BINDING_BYTES;
  private static final int CURSOR_BYTES = PAYLOAD_BYTES + SIGNATURE_BYTES;

  private final SecretKeySpec signingKey;

  ListingCursors(ListingProperties properties) {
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

  String cursorAfter(ListingQuery query, long anchorId) {
    byte[] payload = ByteBuffer.allocate(PAYLOAD_BYTES)
        .put(FORMAT_VERSION)
        .putLong(anchorId)
        .put(bindingOf(query))
        .array();

    byte[] signedPayload = ByteBuffer.allocate(CURSOR_BYTES)
        .put(payload)
        .put(macOf(payload))
        .array();

    return Base64.getUrlEncoder().withoutPadding().encodeToString(signedPayload);
  }

  long anchorOf(ListingQuery query, String cursor) {
    ByteBuffer payloadReader = ByteBuffer.wrap(verifiedPayloadOf(cursor));

    byte version = payloadReader.get();
    if (version != FORMAT_VERSION) {
      throw invalidCursor();
    }

    long anchorId = payloadReader.getLong();
    byte[] binding = new byte[BINDING_BYTES];
    payloadReader.get(binding);

    if (!MessageDigest.isEqual(binding, bindingOf(query))) {
      throw new ProblemConditionException(ProblemCondition.CURSOR_OF_ANOTHER_QUERY);
    }

    return anchorId;
  }

  private byte[] verifiedPayloadOf(String cursor) {
    byte[] signedPayload = decodedCursor(cursor);
    byte[] payload = Arrays.copyOfRange(signedPayload, 0, PAYLOAD_BYTES);
    byte[] signature = Arrays.copyOfRange(signedPayload, PAYLOAD_BYTES, CURSOR_BYTES);

    if (!MessageDigest.isEqual(signature, macOf(payload))) {
      throw invalidCursor();
    }

    return payload;
  }

  private static byte[] decodedCursor(String cursor) {
    byte[] signedPayload;

    try {
      signedPayload = Base64.getUrlDecoder().decode(cursor);
    } catch (IllegalArgumentException _) {
      throw invalidCursor();
    }

    if (signedPayload.length != CURSOR_BYTES) {
      throw invalidCursor();
    }

    return signedPayload;
  }

  private static ProblemConditionException invalidCursor() {
    return new ProblemConditionException(ProblemCondition.INVALID_CURSOR);
  }

  private byte[] bindingOf(ListingQuery query) {
    String callerDescription = query.companyId() + "|" + query.appUserId();
    String listingDescription = scopeOf(query.scope()) + "|" + query.order().identifier() + filtersOf(query);
    String queryDescription = "listing-query|" + callerDescription + "|" + listingDescription;

    byte[] fullBinding = macOf(queryDescription.getBytes(StandardCharsets.UTF_8));

    return Arrays.copyOf(fullBinding, BINDING_BYTES);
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

  private static String filtersOf(ListingQuery query) {
    String filterDescription = query.filters().canonicalForm();

    if (filterDescription.isEmpty()) {
      return "";
    }

    return "|" + filterDescription;
  }

  private static String scopeOf(ListingScope scope) {
    return switch (scope) {
      case TopLevel _ -> "top-level";
      case ChildrenOf(long folderId) -> "children-of-" + folderId;
      case SubtreeOf(long folderId) -> "subtree-of-" + folderId;
      case SharedWithTheCaller _ -> "shared-with-the-caller";
      case TrashOfTheCaller _ -> "trash-of-the-caller";
    };
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.SharedWithTheCaller;
import io.github.vadimbabich.workspace.folders.ListingScope.SubtreeOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.folders.ListingScope.TrashOfTheCaller;
import io.github.vadimbabich.workspace.web.CursorSignature;
import java.nio.ByteBuffer;
import org.springframework.stereotype.Component;

// A cursor carries the anchor item, bound to its query.
@Component
class ListingCursors {

  private static final byte FORMAT_VERSION = 1;
  private static final int PAYLOAD_BYTES = Byte.BYTES + Long.BYTES + CursorSignature.BINDING_BYTES;

  private final CursorSignature signature;

  ListingCursors(CursorSignature signature) {
    this.signature = signature;
  }

  String cursorAfter(ListingQuery query, long anchorId) {
    byte[] payload = ByteBuffer.allocate(PAYLOAD_BYTES)
        .put(FORMAT_VERSION)
        .putLong(anchorId)
        .put(signature.bindingOf(descriptionOf(query)))
        .array();

    return signature.signed(payload);
  }

  long anchorOf(ListingQuery query, String cursor) {
    ByteBuffer payloadReader = ByteBuffer.wrap(signature.verifiedPayloadOf(cursor, PAYLOAD_BYTES));

    byte version = payloadReader.get();
    if (version != FORMAT_VERSION) {
      throw CursorSignature.invalidCursor();
    }

    long anchorId = payloadReader.getLong();
    byte[] binding = new byte[CursorSignature.BINDING_BYTES];
    payloadReader.get(binding);

    signature.requireBinding(binding, descriptionOf(query));

    return anchorId;
  }

  private static String descriptionOf(ListingQuery query) {
    String callerDescription = query.companyId() + "|" + query.appUserId();
    String listingDescription = scopeOf(query.scope()) + "|" + query.order().identifier() + filtersOf(query);

    return "listing-query|" + callerDescription + "|" + listingDescription;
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

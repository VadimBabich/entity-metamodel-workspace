package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;
import io.github.vadimbabich.workspace.audit.AuditQuery.Position;
import io.github.vadimbabich.workspace.audit.AuditQuery.TransactionPosition;
import io.github.vadimbabich.workspace.web.CursorSignature;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.springframework.stereotype.Component;

// Carries the position itself, unlike a folder listing's cursor: the record's time also selects the months to read.
@Component
class AuditCursors {

  private static final byte FORMAT_VERSION = 1;
  private static final int PAYLOAD_BYTES = Byte.BYTES + 2 * Long.BYTES + CursorSignature.BINDING_BYTES;

  private final CursorSignature signature;

  AuditCursors(CursorSignature signature) {
    this.signature = signature;
  }

  String cursorAfter(AuditQuery query, Position lastRead) {
    return cursorOf(descriptionOf(query), microsecondsOf(lastRead), lastRead.recordId());
  }

  String cursorAfter(OwnAuditQuery query, Position lastRead) {
    return cursorOf(descriptionOf(query), microsecondsOf(lastRead), lastRead.recordId());
  }

  String cursorAfter(AuditQuery query, TransactionPosition lastRead) {
    return cursorOf(descriptionOf(query), lastRead.transactionNumber(), lastRead.recordId());
  }

  Position positionOf(AuditQuery query, String cursor) {
    return positionIn(verifiedNumbersOf(descriptionOf(query), cursor));
  }

  Position positionOf(OwnAuditQuery query, String cursor) {
    return positionIn(verifiedNumbersOf(descriptionOf(query), cursor));
  }

  TransactionPosition transactionPositionOf(AuditQuery query, String cursor) {
    ByteBuffer sortedBy = verifiedNumbersOf(descriptionOf(query), cursor);
    long transactionNumber = sortedBy.getLong();

    return new TransactionPosition(transactionNumber, sortedBy.getLong());
  }

  private static long microsecondsOf(Position lastRead) {
    return ChronoUnit.MICROS.between(Instant.EPOCH, lastRead.recordedAt());
  }

  private static Position positionIn(ByteBuffer sortedBy) {
    Instant recordedAt = Instant.EPOCH.plus(sortedBy.getLong(), ChronoUnit.MICROS);

    return new Position(recordedAt, sortedBy.getLong());
  }

  private String cursorOf(String queryDescription, long sortedByFirst, long recordId) {
    byte[] payload = ByteBuffer.allocate(PAYLOAD_BYTES)
        .put(FORMAT_VERSION)
        .putLong(sortedByFirst)
        .putLong(recordId)
        .put(signature.bindingOf(queryDescription))
        .array();

    return signature.signed(payload);
  }

  // What the two numbers mean follows from the order, to which the cursor is bound.
  private ByteBuffer verifiedNumbersOf(String queryDescription, String cursor) {
    ByteBuffer payloadReader = ByteBuffer.wrap(signature.verifiedPayloadOf(cursor, PAYLOAD_BYTES));

    byte version = payloadReader.get();
    if (version != FORMAT_VERSION) {
      throw CursorSignature.invalidCursor();
    }

    byte[] numbers = new byte[2 * Long.BYTES];
    payloadReader.get(numbers);
    byte[] binding = new byte[CursorSignature.BINDING_BYTES];
    payloadReader.get(binding);

    signature.requireBinding(binding, queryDescription);

    return ByteBuffer.wrap(numbers);
  }

  private static String descriptionOf(AuditQuery query) {
    return "audit-query|" + query.companyId() + "|" + query.appUserId() + "|" + query.order() + "|"
        + descriptionOf(query.filters());
  }

  // Begins unlike the company's query, so neither operation takes a cursor of the other.
  private static String descriptionOf(OwnAuditQuery query) {
    return "own-audit-query|" + query.companyId() + "|" + query.appUserId() + "|" + descriptionOf(query.filters());
  }

  // With each filter's length: an actor may contain any separator, and two queries must not read alike.
  private static String descriptionOf(Filters filters) {
    StringBuilder description = new StringBuilder();

    for (Map.Entry<String, String> filter : filters.byParameterName().entrySet()) {
      String filterText = filter.getValue();

      description.append(filter.getKey()).append(":")
          .append(filterText.length()).append("#").append(filterText).append(";");
    }

    return description.toString();
  }
}

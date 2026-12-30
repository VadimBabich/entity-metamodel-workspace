package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.domain.AuditRecord;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

record AuditQuery(long companyId, long appUserId, Filters filters, Order order) {

  /** Named as in the contract. A cursor and the record of a read hold the name. */
  enum Order {
    NEWEST_FIRST,
    TRANSACTION_NUMBER
  }

  /** The item's id stays as given: the record of the read names it even when it can name no item. */
  record Filters(
      @Nullable String itemId,
      @Nullable String actor,
      @Nullable String subject,
      @Nullable String action,
      @Nullable String outcome,
      @Nullable Instant recordedFrom,
      @Nullable Instant recordedBefore) {

    static final Filters NONE = new Filters(null, null, null, null, null, null, null);

    Map<String, String> byParameterName() {
      Map<String, String> givenFilters = new LinkedHashMap<>();
      putGiven(givenFilters, "itemId", itemId);
      putGiven(givenFilters, "actor", actor);
      putGiven(givenFilters, "subjectKind", inTheContractsCase(subject));
      putGiven(givenFilters, "action", inTheContractsCase(action));
      putGiven(givenFilters, "outcome", inTheContractsCase(outcome));
      putGiven(givenFilters, "recordedFrom", recordedFrom);
      putGiven(givenFilters, "recordedBefore", recordedBefore);

      return Collections.unmodifiableMap(givenFilters);
    }

    private static void putGiven(Map<String, String> givenFilters, String parameterName, @Nullable Object filter) {
      if (filter != null) {
        givenFilters.put(parameterName, filter.toString());
      }
    }

    private static @Nullable String inTheContractsCase(@Nullable String storedWord) {
      if (storedWord == null) {
        return null;
      }

      return AuditRepresentations.contractWordOf(storedWord);
    }
  }

  record Position(Instant recordedAt, long recordId) {

    static Position of(AuditRecord auditRecord) {
      return new Position(auditRecord.recordedAt(), Objects.requireNonNull(auditRecord.id()));
    }
  }

  record TransactionPosition(long transactionNumber, long recordId) {

    /** Numbers start at 0, for the oldest records, and record ids at 1. */
    static final TransactionPosition BEFORE_EVERY_RECORD = new TransactionPosition(0, 0);

    static TransactionPosition of(AuditRecord auditRecord) {
      return new TransactionPosition(auditRecord.transactionNumber(), Objects.requireNonNull(auditRecord.id()));
    }
  }
}

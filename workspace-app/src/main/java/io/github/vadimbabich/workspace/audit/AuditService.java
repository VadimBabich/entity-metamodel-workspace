package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;
import io.github.vadimbabich.workspace.audit.AuditQuery.Order;
import io.github.vadimbabich.workspace.audit.AuditQuery.Position;
import io.github.vadimbabich.workspace.audit.AuditQuery.TransactionPosition;
import io.github.vadimbabich.workspace.config.AuditFunctions;
import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.github.vadimbabich.workspace.identity.Caller;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class AuditService {

  private final AuditRecordRepository records;
  private final AuditCursors cursors;
  private final AuditFunctions auditFunctions;

  AuditService(AuditRecordRepository records, AuditCursors cursors, AuditFunctions auditFunctions) {
    this.records = records;
    this.cursors = cursors;
    this.auditFunctions = auditFunctions;
  }

  // Not read-only: a page is given out only with the record that it was read. The page is read first, so it does not
  // hold that record.
  @Transactional
  Mono<AuditPage> page(Caller administrator, Filters filters, Order order, int limit, @Nullable String cursor) {
    AuditQuery query = new AuditQuery(administrator.companyId(), administrator.appUserId(), filters, order);

    return pageOf(query, limit, cursor)
        .flatMap(page -> auditFunctions.recordRead(detailsOf(query)).thenReturn(page));
  }

  // Not recorded: the list would fill with its own reads.
  @Transactional(readOnly = true)
  Mono<AuditPage> ownPage(Caller caller, Filters filters, int limit, @Nullable String cursor) {
    OwnAuditQuery query = new OwnAuditQuery(caller.companyId(), caller.appUserId(), caller.sub(), filters);

    return ownRecords(query, limit, cursor)
        .map(page -> ownPageOf(query, page));
  }

  private Mono<Slice<ListedRecord>> ownRecords(OwnAuditQuery query, int limit, @Nullable String cursor) {
    if (cursor == null) {
      return records.ownNewestFirst(query, limit);
    }

    return Mono.fromCallable(() -> cursors.positionOf(query, cursor))
        .flatMap(lastRead -> records.ownNewestFirstAfter(query, lastRead, limit));
  }

  private AuditPage ownPageOf(OwnAuditQuery query, Slice<ListedRecord> page) {
    if (!page.hasNext()) {
      return new AuditPage(page.getContent(), Optional.empty());
    }

    Position lastRead = Position.of(page.getContent().getLast().auditRecord());

    return new AuditPage(page.getContent(), Optional.of(cursors.cursorAfter(query, lastRead)));
  }

  private Mono<AuditPage> pageOf(AuditQuery query, int limit, @Nullable String cursor) {
    return switch (query.order()) {
      case NEWEST_FIRST -> newestFirst(query, limit, cursor);
      case TRANSACTION_NUMBER -> byTransaction(query, limit, cursor);
    };
  }

  private Mono<AuditPage> newestFirst(AuditQuery query, int limit, @Nullable String cursor) {
    if (cursor == null) {
      return records.newestFirst(query, limit)
          .map(page -> newestFirstPageOf(query, page));
    }

    return Mono.fromCallable(() -> cursors.positionOf(query, cursor))
        .flatMap(lastRead -> records.newestFirstAfter(query, lastRead, limit))
        .map(page -> newestFirstPageOf(query, page));
  }

  private AuditPage newestFirstPageOf(AuditQuery query, Slice<ListedRecord> page) {
    if (!page.hasNext()) {
      return new AuditPage(page.getContent(), Optional.empty());
    }

    Position lastRead = Position.of(page.getContent().getLast().auditRecord());

    return new AuditPage(page.getContent(), Optional.of(cursors.cursorAfter(query, lastRead)));
  }

  private Mono<AuditPage> byTransaction(AuditQuery query, int limit, @Nullable String cursor) {
    return Mono.fromCallable(() -> placeToStartFrom(query, cursor))
        .flatMap(start -> pageByTransactionFrom(query, start, limit));
  }

  private Mono<AuditPage> pageByTransactionFrom(AuditQuery query, TransactionPosition start, int limit) {
    return records.byTransactionAfter(query, start, limit)
        .map(page -> pageByTransactionOf(query, start, page));
  }

  private TransactionPosition placeToStartFrom(AuditQuery query, @Nullable String cursor) {
    if (cursor == null) {
      return TransactionPosition.BEFORE_EVERY_RECORD;
    }

    return cursors.transactionPositionOf(query, cursor);
  }

  // Always with a cursor, unlike newest first: a program keeps the last one and later asks for what was added since.
  private AuditPage pageByTransactionOf(AuditQuery query, TransactionPosition start, Slice<ListedRecord> page) {
    TransactionPosition lastRead = start;

    if (page.hasContent()) {
      lastRead = TransactionPosition.of(page.getContent().getLast().auditRecord());
    }

    return new AuditPage(page.getContent(), Optional.of(cursors.cursorAfter(query, lastRead)));
  }

  private static AuditMembers detailsOf(AuditQuery query) {
    Map<String, @Nullable Object> details = new LinkedHashMap<>();
    details.put("order", query.order().name());
    details.putAll(query.filters().byParameterName());

    return new AuditMembers(details);
  }
}

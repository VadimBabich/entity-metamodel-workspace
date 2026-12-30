package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;
import io.github.vadimbabich.workspace.audit.AuditQuery.Order;
import io.github.vadimbabich.workspace.contract.api.AuditApi;
import io.github.vadimbabich.workspace.contract.model.AuditAction;
import io.github.vadimbabich.workspace.contract.model.AuditOrder;
import io.github.vadimbabich.workspace.contract.model.AuditOutcome;
import io.github.vadimbabich.workspace.contract.model.AuditRecordPage;
import io.github.vadimbabich.workspace.contract.model.AuditSubjectKind;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.RequestedTimes;
import java.time.OffsetDateTime;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class AuditController implements AuditApi {

  private final AuditService audit;

  AuditController(AuditService audit) {
    this.audit = audit;
  }

  @Override
  public Mono<AuditRecordPage> listAuditRecords(
      @Nullable String itemId, @Nullable String actor, @Nullable AuditSubjectKind subjectKind,
      @Nullable AuditAction action, @Nullable AuditOutcome outcome, @Nullable OffsetDateTime recordedFrom,
      @Nullable OffsetDateTime recordedBefore, AuditOrder order, Integer limit, @Nullable String cursor,
      ServerWebExchange exchange) {
    Filters filters = new Filters(
        itemId,
        actor,
        AuditRepresentations.storedWordOf(subjectKind),
        AuditRepresentations.storedWordOf(action),
        AuditRepresentations.storedWordOf(outcome),
        RequestedTimes.instantOf(recordedFrom),
        RequestedTimes.instantOf(recordedBefore));

    return Caller.current()
        .flatMap(administrator -> audit.page(administrator, filters, Order.valueOf(order.name()), limit, cursor))
        .map(AuditRepresentations::pageOf);
  }

  @Override
  public Mono<AuditRecordPage> listOwnAuditRecords(
      @Nullable String itemId, @Nullable AuditSubjectKind subjectKind, @Nullable AuditAction action,
      @Nullable OffsetDateTime recordedFrom, @Nullable OffsetDateTime recordedBefore, Integer limit,
      @Nullable String cursor, ServerWebExchange exchange) {
    Filters filters = new Filters(
        itemId,
        null,
        AuditRepresentations.storedWordOf(subjectKind),
        AuditRepresentations.storedWordOf(action),
        null,
        RequestedTimes.instantOf(recordedFrom),
        RequestedTimes.instantOf(recordedBefore));

    return Caller.current()
        .flatMap(caller -> audit.ownPage(caller, filters, limit, cursor))
        .map(AuditRepresentations::ownPageOf);
  }
}

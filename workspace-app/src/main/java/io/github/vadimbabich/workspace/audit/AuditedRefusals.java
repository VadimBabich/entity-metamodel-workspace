package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.config.AuditFunctions.Refusal;
import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.github.vadimbabich.workspace.identity.TokenHolder;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.RefusalRecorder;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
class AuditedRefusals implements RefusalRecorder {

  private static final Logger LOG = LoggerFactory.getLogger(AuditedRefusals.class);

  // A refusal by role needs no database, so it must not wait long for one.
  private static final Duration LONGEST_RECORDING = Duration.ofSeconds(2);
  private static final Set<ProblemCondition> RECORDED_CONDITIONS =
      Set.of(ProblemCondition.PERMISSION_DENIED, ProblemCondition.QUOTA_EXCEEDED, ProblemCondition.ITEM_NOT_FOUND);
  private static final List<String> STORAGE_FIGURES = List.of("scope", "limitBytes", "usedBytes", "requestedBytes");

  private final RefusalService refusals;
  private final Tracer tracer;

  AuditedRefusals(RefusalService refusals, Tracer tracer) {
    this.refusals = refusals;
    this.tracer = tracer;
  }

  @Override
  public Mono<Void> recordRefusal(ServerWebExchange exchange, ProblemDetail problem) {
    RefusedRequest refusedRequest = RefusedRequest.of(exchange.getRequest());

    return recorded(exchange, problem, refusedRequest);
  }

  @Override
  public Mono<Void> recordRefusedReference(
      ServerWebExchange exchange, ProblemDetail problem, Optional<Long> referencedItemId) {
    RefusedRequest refusedRequest = RefusedRequest.of(exchange.getRequest()).naming(referencedItemId);

    return recorded(exchange, problem, refusedRequest);
  }

  private Mono<Void> recorded(ServerWebExchange exchange, ProblemDetail problem, RefusedRequest refusedRequest) {
    Optional<ProblemCondition> condition = ProblemCondition.namedBy(problem).filter(RECORDED_CONDITIONS::contains);

    if (condition.isEmpty()) {
      return Mono.empty();
    }

    String problemCode = condition.get().code();
    AuditMembers details = storageFiguresIn(problem);

    return exchange.getPrincipal()
        .flatMap(principal -> Mono.justOrEmpty(TokenHolder.of(principal)))
        .map(tokenHolder -> refusalOf(refusedRequest, problemCode, details, tokenHolder))
        .flatMap(refusals::record)
        .timeout(LONGEST_RECORDING)
        .onErrorResume(Exception.class, failure -> leftUnrecorded(exchange, failure));
  }

  private Refusal refusalOf(
      RefusedRequest refusedRequest, String problemCode, AuditMembers details, TokenHolder tokenHolder) {
    return new Refusal(
        problemCode,
        refusedRequest.action(),
        refusedRequest.itemId(),
        refusedRequest.inTrash(),
        details,
        currentTraceId(),
        tokenHolder.companyAlias(),
        tokenHolder.subject());
  }

  private static AuditMembers storageFiguresIn(ProblemDetail problem) {
    Map<String, Object> properties = problem.getProperties();

    if (properties == null) {
      return new AuditMembers(Map.of());
    }

    Map<String, @Nullable Object> storageFigures = new LinkedHashMap<>();

    for (String figure : STORAGE_FIGURES) {
      if (properties.containsKey(figure)) {
        storageFigures.put(figure, properties.get(figure));
      }
    }

    return new AuditMembers(storageFigures);
  }

  private String currentTraceId() {
    Span currentSpan = tracer.currentSpan();

    if (currentSpan == null) {
      return "";
    }

    return currentSpan.context().traceId();
  }

  private static Mono<Void> leftUnrecorded(ServerWebExchange exchange, Exception failure) {
    LOG.atError()
        .addKeyValue("http.request.id", exchange.getRequest().getId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("A refused request could not be recorded in the audit trail; the caller got the refusal");

    return Mono.empty();
  }
}

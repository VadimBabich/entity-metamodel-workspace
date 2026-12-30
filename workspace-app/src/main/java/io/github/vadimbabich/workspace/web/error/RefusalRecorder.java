package io.github.vadimbabich.workspace.web.error;

import java.util.Optional;
import org.springframework.http.ProblemDetail;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Adds a refused request to the audit trail when it is of a kind the trail keeps. Never fails: the caller gets the
 * refusal with or without its record.
 */
public interface RefusalRecorder {

  /** For a refusal about the item in the request's path, or about no item. */
  Mono<Void> recordRefusal(ServerWebExchange exchange, ProblemDetail problem);

  /** For a refusal about an item the request's body names; empty when that id names no stored key. */
  Mono<Void> recordRefusedReference(ServerWebExchange exchange, ProblemDetail problem, Optional<Long> referencedItemId);
}

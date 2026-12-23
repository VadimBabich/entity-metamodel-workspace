package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import reactor.core.publisher.Mono;

final class Refusals {

  private Refusals() {
  }

  static <T> Mono<T> refused(ProblemCondition condition) {
    return Mono.error(() -> new ProblemConditionException(condition));
  }

  static Mono<Void> confirmedOr(Mono<Boolean> check, ProblemCondition refusal) {
    return check
        .filter(Boolean::booleanValue)
        .switchIfEmpty(refused(refusal))
        .then();
  }

  static <T> Mono<T> grantedOrRefused(Boolean granted, T item) {
    if (!Boolean.TRUE.equals(granted)) {
      return refused(ProblemCondition.PERMISSION_DENIED);
    }

    return Mono.just(item);
  }

  static <T> Mono<T> missingRoot() {
    return Mono.error(() -> new IllegalStateException("the caller's company has no root folder"));
  }
}

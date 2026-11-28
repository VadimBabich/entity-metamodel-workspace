package io.github.vadimbabich.workspace.identity;

import java.io.Serializable;
import reactor.core.publisher.Mono;

public record Caller(long companyId, long appUserId, String sub) implements Serializable {

  public static Mono<Caller> current() {
    return CallerAuthentication.current()
        .map(CallerAuthentication::getPrincipal)
        .switchIfEmpty(Mono.error(() -> new IllegalStateException("the request's security context carries no caller")));
  }
}

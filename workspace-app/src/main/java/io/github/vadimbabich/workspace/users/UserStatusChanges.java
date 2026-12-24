package io.github.vadimbabich.workspace.users;

import io.github.vadimbabich.workspace.identity.Caller;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
class UserStatusChanges {

  private final UserStatusService statuses;

  UserStatusChanges(UserStatusService statuses) {
    this.statuses = statuses;
  }

  Mono<Void> markInactive(Caller administrator, String subject) {
    return statuses.markInactive(administrator, subject)
        .onErrorResume(DuplicateKeyException.class, _ -> Mono.empty());
  }

  Mono<Void> markActive(Caller administrator, String subject) {
    return statuses.markActive(administrator, subject);
  }
}

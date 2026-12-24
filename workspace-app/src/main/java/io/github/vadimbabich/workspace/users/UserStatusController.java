package io.github.vadimbabich.workspace.users;

import io.github.vadimbabich.workspace.contract.api.UsersApi;
import io.github.vadimbabich.workspace.contract.model.UserState;
import io.github.vadimbabich.workspace.contract.model.UserStatusChange;
import io.github.vadimbabich.workspace.identity.Caller;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class UserStatusController implements UsersApi {

  private final UserStatusService statuses;

  UserStatusController(UserStatusService statuses) {
    this.statuses = statuses;
  }

  @Override
  public Mono<UserStatusChange> changeUserStatus(Mono<UserStatusChange> userStatusChange, ServerWebExchange exchange) {
    return Caller.current()
        .zipWith(userStatusChange, this::changed)
        .flatMap(changing -> changing);
  }

  private Mono<UserStatusChange> changed(Caller administrator, UserStatusChange requested) {
    if (requested.getStatus() == UserState.ACTIVE) {
      return statuses.markActive(administrator, requested.getSubject())
          .thenReturn(requested);
    }

    return markedInactive(administrator, requested.getSubject())
        .thenReturn(requested);
  }

  private Mono<Void> markedInactive(Caller administrator, String subject) {
    return statuses.markInactive(administrator, subject)
        .onErrorResume(DuplicateKeyException.class, _ -> Mono.empty());
  }
}

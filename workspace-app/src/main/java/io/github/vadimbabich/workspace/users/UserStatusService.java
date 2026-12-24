package io.github.vadimbabich.workspace.users;

import io.github.vadimbabich.workspace.directory.InactiveUserRepository;
import io.github.vadimbabich.workspace.domain.InactiveUser;
import io.github.vadimbabich.workspace.identity.Caller;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

@Service
class UserStatusService {

  private final InactiveUserRepository inactiveUsers;

  UserStatusService(InactiveUserRepository inactiveUsers) {
    this.inactiveUsers = inactiveUsers;
  }

  @Transactional
  Mono<Void> markInactive(Caller administrator, String subject) {
    InactiveUser mark = InactiveUser.newlyMarked(administrator.companyId(), subject, administrator.sub());

    return inactiveUsers.isMarked(administrator.companyId(), subject)
        .filter(alreadyMarked -> !alreadyMarked)
        .flatMap(_ -> inactiveUsers.save(mark))
        .then();
  }

  @Transactional
  Mono<Void> markActive(Caller administrator, String subject) {
    return inactiveUsers.unmark(administrator.companyId(), subject);
  }
}

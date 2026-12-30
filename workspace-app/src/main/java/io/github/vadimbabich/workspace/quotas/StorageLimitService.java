package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.identity.Caller;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// A limit of null is the default.
@Service
class StorageLimitService {

  private final CompanyStorageRepository companies;
  private final UserStorageRepository users;

  StorageLimitService(CompanyStorageRepository companies, UserStorageRepository users) {
    this.companies = companies;
    this.users = users;
  }

  @Transactional
  Mono<Void> limitTheCompany(Caller administrator, @Nullable Long limitBytes) {
    return companies.setLimit(administrator.companyId(), limitBytes, administrator.sub());
  }

  @Transactional
  Mono<Void> limitTheUser(Caller administrator, String subject, @Nullable Long limitBytes) {
    return users.setLimit(administrator.companyId(), subject, limitBytes, administrator.sub());
  }
}

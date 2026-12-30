package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.domain.StorageDefault;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

/** A company or user without a row has stored nothing and has the default limit. */
@Service
public class StorageQuotaService {

  private final StorageDefaultRepository defaults;
  private final CompanyStorageRepository companies;
  private final UserStorageRepository users;

  StorageQuotaService(
      StorageDefaultRepository defaults, CompanyStorageRepository companies, UserStorageRepository users) {
    this.defaults = defaults;
    this.companies = companies;
    this.users = users;
  }

  @Transactional(readOnly = true)
  public Mono<RemainingStorage> remainingFor(Caller caller) {
    return defaults.defaultLimits()
        .flatMap(defaultLimits -> remainingFor(caller, defaultLimits));
  }

  private Mono<RemainingStorage> remainingFor(Caller caller, StorageDefault defaultLimits) {
    return allowanceOfTheCompany(caller, defaultLimits.companyBytes())
        .zipWith(allowanceOfTheUser(caller, defaultLimits.userBytes()), RemainingStorage::new);
  }

  private Mono<Allowance> allowanceOfTheCompany(Caller caller, long defaultLimit) {
    return companies.storageOf(caller.companyId())
        .map(counted -> Allowance.of(counted.limitBytes(), defaultLimit, counted.usedBytes()))
        .defaultIfEmpty(new Allowance(defaultLimit, 0));
  }

  private Mono<Allowance> allowanceOfTheUser(Caller caller, long defaultLimit) {
    return users.storageOf(caller.companyId(), caller.sub())
        .map(counted -> Allowance.of(counted.limitBytes(), defaultLimit, counted.usedBytes()))
        .defaultIfEmpty(new Allowance(defaultLimit, 0));
  }
}

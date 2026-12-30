package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.directory.AppUserRepository;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.StorageDefault;
import io.github.vadimbabich.workspace.domain.UserStorage;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.query.ActorName;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

// A company or user without a row has used nothing and has the default limit.
@Service
class StorageUsageService {

  private final StorageDefaultRepository defaults;
  private final CompanyStorageRepository companies;
  private final UserStorageRepository users;
  private final TrashedUsageRepository trash;
  private final AppUserRepository knownUsers;

  StorageUsageService(
      StorageDefaultRepository defaults, CompanyStorageRepository companies, UserStorageRepository users,
      TrashedUsageRepository trash, AppUserRepository knownUsers) {
    this.defaults = defaults;
    this.companies = companies;
    this.users = users;
    this.trash = trash;
    this.knownUsers = knownUsers;
  }

  @Transactional(readOnly = true)
  Mono<StorageFigures> usageOfTheCompany(Caller caller) {
    long companyId = caller.companyId();

    return defaults.defaultLimits()
        .flatMap(defaultLimits -> companyAllowance(companyId, defaultLimits))
        .zipWhen(_ -> trash.trashedBytesOf(companyId), StorageFigures::new);
  }

  @Transactional(readOnly = true)
  Mono<StorageFigures> usageOfTheCaller(Caller caller) {
    return figuresOf(caller.companyId(), caller.sub());
  }

  @Transactional(readOnly = true)
  Mono<UserStorageFigures> usageOfTheUser(Caller caller, String subject) {
    long companyId = caller.companyId();

    return figuresOf(companyId, subject)
        .zipWhen(_ -> nameOf(companyId, subject), (figures, name) -> new UserStorageFigures(subject, name, figures));
  }

  @Transactional(readOnly = true)
  Mono<Slice<UserStorageFigures>> usageOfTheUsers(Caller caller, Pageable pageRequest) {
    long companyId = caller.companyId();

    return defaults.defaultLimits()
        .zipWhen(_ -> users.largestFirst(companyId, pageRequest))
        .flatMap(page -> withTheirTrash(companyId, page.getT2(), page.getT1()));
  }

  private Mono<Slice<UserStorageFigures>> withTheirTrash(
      long companyId, Slice<CountedUser> page, StorageDefault defaultLimits) {
    if (!page.hasContent()) {
      return Mono.just(new SliceImpl<>(List.of(), page.getPageable(), false));
    }

    List<String> subjects = new ArrayList<>();

    for (CountedUser user : page) {
      subjects.add(user.storage().sub());
    }

    return trash.trashedBytesOf(companyId, subjects)
        .map(trashedBytes -> figuresOf(page, trashedBytes, defaultLimits));
  }

  private static Slice<UserStorageFigures> figuresOf(
      Slice<CountedUser> page, Map<String, Long> trashedBytes, StorageDefault defaultLimits) {
    return page.map(user -> figuresOf(user, trashedBytes, defaultLimits));
  }

  private static UserStorageFigures figuresOf(
      CountedUser user, Map<String, Long> trashedBytes, StorageDefault defaultLimits) {
    String subject = user.storage().sub();
    Allowance allowance = allowanceOf(user.storage(), defaultLimits);
    StorageFigures figures = new StorageFigures(allowance, trashedBytes.getOrDefault(subject, 0L));

    return new UserStorageFigures(subject, user.name(), figures);
  }

  private Mono<StorageFigures> figuresOf(long companyId, String subject) {
    return defaults.defaultLimits()
        .flatMap(defaultLimits -> userAllowance(companyId, subject, defaultLimits))
        .zipWhen(_ -> trash.trashedBytesOf(companyId, List.of(subject)),
            (allowance, trashedBytes) -> new StorageFigures(allowance, trashedBytes.getOrDefault(subject, 0L)));
  }

  private Mono<Allowance> companyAllowance(long companyId, StorageDefault defaultLimits) {
    return companies.storageOf(companyId)
        .map(counted -> Allowance.of(counted.limitBytes(), defaultLimits.companyBytes(), counted.usedBytes()))
        .defaultIfEmpty(new Allowance(defaultLimits.companyBytes(), 0));
  }

  private Mono<Allowance> userAllowance(long companyId, String subject, StorageDefault defaultLimits) {
    return users.storageOf(companyId, subject)
        .map(counted -> allowanceOf(counted, defaultLimits))
        .defaultIfEmpty(new Allowance(defaultLimits.userBytes(), 0));
  }

  private static Allowance allowanceOf(UserStorage counted, StorageDefault defaultLimits) {
    return Allowance.of(counted.limitBytes(), defaultLimits.userBytes(), counted.usedBytes());
  }

  private Mono<Optional<ActorName>> nameOf(long companyId, String subject) {
    return knownUsers.withSub(companyId, subject)
        .map(StorageUsageService::nameOf)
        .defaultIfEmpty(Optional.empty());
  }

  private static Optional<ActorName> nameOf(AppUser knownUser) {
    return Optional.of(knownUser::displayName);
  }
}

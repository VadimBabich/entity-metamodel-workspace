package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.contract.api.StorageApi;
import io.github.vadimbabich.workspace.contract.model.CompanyStorageLimit;
import io.github.vadimbabich.workspace.contract.model.StorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageLimitChange;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsagePage;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openapitools.jackson.nullable.JsonNullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class StorageController implements StorageApi {

  private final StorageUsageService usage;
  private final StorageLimitChanges limitChanges;

  StorageController(StorageUsageService usage, StorageLimitChanges limitChanges) {
    this.usage = usage;
    this.limitChanges = limitChanges;
  }

  @Override
  public Mono<StorageUsage> getOwnUsage(ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(usage::usageOfTheCaller)
        .map(StorageRepresentations::usageOf);
  }

  @Override
  public Mono<StorageUsage> getCompanyUsage(ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(usage::usageOfTheCompany)
        .map(StorageRepresentations::usageOf);
  }

  @Override
  public Mono<UserStorageUsagePage> listUserUsage(
      @Nullable String subject, Integer page, Integer size, ServerWebExchange exchange) {
    PageRequest pageRequest = PageRequest.of(page, size);

    return Caller.current()
        .flatMap(administrator -> listedUsers(administrator, subject, pageRequest))
        .map(StorageRepresentations::pageOf);
  }

  @Override
  public Mono<StorageUsage> setCompanyStorageLimit(
      Mono<CompanyStorageLimit> companyStorageLimit, ServerWebExchange exchange) {
    return Caller.current()
        .zipWith(companyStorageLimit, this::limited)
        .flatMap(limiting -> limiting)
        .map(StorageRepresentations::usageOf);
  }

  @Override
  public Mono<UserStorageUsage> changeUserStorageLimit(
      Mono<UserStorageLimitChange> userStorageLimitChange, ServerWebExchange exchange) {
    return Caller.current()
        .zipWith(userStorageLimitChange, this::limited)
        .flatMap(limiting -> limiting)
        .map(StorageRepresentations::usageOf);
  }

  private Mono<StorageFigures> limited(Caller administrator, CompanyStorageLimit requested) {
    requireNamed(requested.getLimitBytes());

    return limitChanges.limitTheCompany(administrator, requested.getLimitBytes().orElse(null));
  }

  private Mono<UserStorageFigures> limited(Caller administrator, UserStorageLimitChange requested) {
    requireNamed(requested.getLimitBytes());

    return limitChanges.limitTheUser(administrator, requested.getSubject(), requested.getLimitBytes().orElse(null));
  }

  // Null is the default limit, so the contract cannot require the member: a left out one would reset the limit.
  private static void requireNamed(JsonNullable<Long> limitBytes) {
    if (!limitBytes.isPresent()) {
      throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    }
  }

  private Mono<Slice<UserStorageFigures>> listedUsers(
      Caller administrator, @Nullable String subject, PageRequest pageRequest) {
    if (subject == null) {
      return usage.usageOfTheUsers(administrator, pageRequest);
    }

    if (pageRequest.getPageNumber() > 0) {
      return Mono.just(new SliceImpl<>(List.of(), pageRequest, false));
    }

    return usage.usageOfTheUser(administrator, subject)
        .map(theUser -> new SliceImpl<>(List.of(theUser), pageRequest, false));
  }
}

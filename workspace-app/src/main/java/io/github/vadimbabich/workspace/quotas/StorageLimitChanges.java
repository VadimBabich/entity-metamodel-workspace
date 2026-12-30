package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.identity.Caller;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Another change or a first upload can insert the row first. The key clash ends the transaction, so the change is
// repeated in a new one.
@Component
class StorageLimitChanges {

  private final StorageLimitService limits;
  private final StorageUsageService usage;

  StorageLimitChanges(StorageLimitService limits, StorageUsageService usage) {
    this.limits = limits;
    this.usage = usage;
  }

  // Read after the commit: the walk of the trash would hold the counter's row, and every upload would wait for it.
  Mono<StorageFigures> limitTheCompany(Caller administrator, @Nullable Long limitBytes) {
    return limits.limitTheCompany(administrator, limitBytes)
        .onErrorResume(DuplicateKeyException.class, _ -> limits.limitTheCompany(administrator, limitBytes))
        .then(Mono.defer(() -> usage.usageOfTheCompany(administrator)));
  }

  Mono<UserStorageFigures> limitTheUser(Caller administrator, String subject, @Nullable Long limitBytes) {
    return limits.limitTheUser(administrator, subject, limitBytes)
        .onErrorResume(DuplicateKeyException.class, _ -> limits.limitTheUser(administrator, subject, limitBytes))
        .then(Mono.defer(() -> usage.usageOfTheUser(administrator, subject)));
  }
}

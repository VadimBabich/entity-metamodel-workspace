package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.StorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsagePage;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import io.github.vadimbabich.workspace.web.Actors;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Slice;

final class StorageRepresentations {

  private StorageRepresentations() {
  }

  static StorageUsage usageOf(StorageFigures figures) {
    Allowance allowance = figures.allowance();

    return new StorageUsage(
        allowance.limitBytes(), allowance.usedBytes(), allowance.remainingBytes(), figures.trashedBytes(),
        figures.state());
  }

  static UserStorageUsage usageOf(UserStorageFigures userFigures) {
    Actor user = Actors.actorOf(userFigures.subject(), userFigures.name().orElse(null));

    return new UserStorageUsage(user, usageOf(userFigures.figures()));
  }

  static UserStorageUsagePage pageOf(Slice<UserStorageFigures> users) {
    List<UserStorageUsage> listedUsers = new ArrayList<>();

    for (UserStorageFigures userFigures : users) {
      listedUsers.add(usageOf(userFigures));
    }

    return new UserStorageUsagePage(listedUsers, users.getNumber(), users.getSize(), users.hasNext());
  }
}

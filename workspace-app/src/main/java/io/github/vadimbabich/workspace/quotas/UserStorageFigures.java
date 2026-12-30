package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;

record UserStorageFigures(String subject, Optional<ActorName> name, StorageFigures figures) {
}

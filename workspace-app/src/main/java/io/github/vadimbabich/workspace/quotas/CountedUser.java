package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.domain.UserStorage;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;

record CountedUser(UserStorage storage, Optional<ActorName> name) {
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;

// The setter's name is there once that user has used the service in the company.
record SetPolicy(AccessPolicy policy, Optional<ActorName> setter) {
}

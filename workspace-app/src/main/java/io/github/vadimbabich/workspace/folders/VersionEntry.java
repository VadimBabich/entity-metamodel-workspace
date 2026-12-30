package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;

record VersionEntry(Version version, Optional<ActorName> author) {
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Version;
import java.util.Optional;

record VersionEntry(Version version, Optional<ActorName> author) {
}

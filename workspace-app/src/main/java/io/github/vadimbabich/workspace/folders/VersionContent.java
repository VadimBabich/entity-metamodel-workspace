package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Version;

record VersionContent(Version version, Blob blob) {
}

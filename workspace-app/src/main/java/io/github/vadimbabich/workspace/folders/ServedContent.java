package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Version;

record ServedContent(String fileName, Version version, Blob blob) {
}

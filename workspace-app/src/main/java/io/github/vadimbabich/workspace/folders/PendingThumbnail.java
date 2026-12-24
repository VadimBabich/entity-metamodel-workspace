package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Rendition;
import io.github.vadimbabich.workspace.domain.Version;

record PendingThumbnail(Rendition rendition, Version version, Blob source) {
}

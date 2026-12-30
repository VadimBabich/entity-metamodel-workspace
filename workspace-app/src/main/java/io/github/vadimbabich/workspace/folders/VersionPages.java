package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.FileVersion;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.web.Actors;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.data.domain.Page;

final class VersionPages {

  private VersionPages() {
  }

  static VersionPage pageOf(Page<VersionEntry> entries) {
    List<FileVersion> versions = new ArrayList<>();

    for (VersionEntry entry : entries.getContent()) {
      versions.add(fileVersionOf(entry));
    }

    return new VersionPage(versions, entries.getNumber(), entries.getSize(), entries.getTotalElements());
  }

  static FileVersion fileVersionOf(VersionEntry entry) {
    Version version = entry.version();

    String versionId = WireIdentifiers.wireFormOf(Objects.requireNonNull(version.id()));
    OffsetDateTime createdAt = NodePages.utcOf(version.createdAt());
    Actor author = Actors.actorOf(version.author(), entry.author().orElse(null));

    FileVersion fileVersion = new FileVersion(versionId, createdAt, author, version.sizeBytes());
    fileVersion.setContentType(version.contentType());

    return fileVersion;
  }
}

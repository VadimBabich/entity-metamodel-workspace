package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** The bytes under one key of the content store. Several versions may share them; the digest is lower-case hex. */
@Table("blob")
public record Blob(
    @Id @Column("blob_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("storage_key") String storageKey,
    @Column("sha256") @Nullable String sha256,
    @Column("stored_etag") @Nullable String storedEtag,
    @ReadOnlyProperty @Column("released_at") @Nullable Instant releasedAt) {

  public static Blob newBlob(long companyId, String storageKey, String sha256, String storedEtag) {
    return new Blob(null, companyId, storageKey, sha256, storedEtag, null);
  }
}

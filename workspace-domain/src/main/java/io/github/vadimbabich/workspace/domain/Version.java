package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** An immutable content state of a file. The newest by creation time, then id, is the current one. */
@Table("version")
public record Version(
    @Id @Column("version_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("node_id") Long nodeId,
    @Column("kind_rank") int kindRank,
    @Column("blob_id") Long blobId,
    @Column("size_bytes") long sizeBytes,
    @Column("content_type") @Nullable String contentType,
    @Column("media_kind") @Nullable Short mediaKind,
    @Column("author") String author,
    @Column("created_at") @Nullable Instant createdAt) {

  public static Version newVersion(
      long companyId, long fileId, long blobId, long sizeBytes, String contentType, short mediaKind, String author) {
    return new Version(null, companyId, fileId, Node.FILE, blobId, sizeBytes, contentType, mediaKind, author, null);
  }

  /** A version of another file over the same blob, so a copy stores no bytes again. */
  public Version sharedWith(long fileId, String author) {
    return new Version(
        null, companyId, fileId, kindRank, blobId, sizeBytes, contentType, mediaKind, author, null);
  }
}

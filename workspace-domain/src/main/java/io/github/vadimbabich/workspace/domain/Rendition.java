package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * A form derived from one version's bytes, such as its thumbnail. Only a ready one has bytes, in a blob of its own.
 */
@Table("rendition")
public record Rendition(
    @Id @Column("rendition_id") Long id,
    @Column("company_id") Long companyId,
    @Column("version_id") Long versionId,
    @Column("kind") String kind,
    @Column("status") String status,
    @Column("attempts") int attempts,
    @Column("blob_id") @Nullable Long blobId,
    @Column("width") @Nullable Integer width,
    @Column("height") @Nullable Integer height,
    @Column("queued_at") Instant queuedAt) {

  public static final String THUMBNAIL = "thumbnail";
  public static final String PENDING = "pending";
  public static final String READY = "ready";
  public static final String FAILED = "failed";
}

package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** One immutable content state of a file, written once; the newest by creation time, then id, is the current one. */
@Table("version")
public record Version(
    @Id @Column("version_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("node_id") Long nodeId,
    @Column("kind_rank") int kindRank,
    @Column("blob_id") Long blobId,
    @Column("size_bytes") long sizeBytes,
    @Column("author") String author,
    @Column("created_at") @Nullable Instant createdAt) {
}

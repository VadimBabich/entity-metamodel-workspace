package io.github.vadimbabich.workspace.domain;

import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** A rendition of a file's newest version. */
@Table("current_rendition")
public record CurrentRendition(
    @Id @Column("rendition_id") Long id,
    @Column("company_id") Long companyId,
    @Column("node_id") Long nodeId,
    @Column("version_id") Long versionId,
    @Column("kind") String kind,
    @Column("status") String status,
    @Column("blob_id") @Nullable Long blobId,
    @Column("width") @Nullable Integer width,
    @Column("height") @Nullable Integer height) {
}

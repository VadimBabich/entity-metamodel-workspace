package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** A blob no version points at any more, whose bytes are to be deleted. */
@Table("unused_blob")
public record UnusedBlob(
    @Id @Column("blob_id") Long blobId,
    @Column("company_id") Long companyId,
    @Column("storage_key") String storageKey) {
}

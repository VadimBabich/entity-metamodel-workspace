package io.github.vadimbabich.workspace.domain;

import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * A storage key some company's blob names, with the store's tag of its bytes. Readable whatever company a transaction
 * names.
 */
@Table("referenced_storage_key")
public record ReferencedStorageKey(
    @Id @Column("blob_id") Long blobId,
    @Column("storage_key") String storageKey,
    @Column("stored_etag") @Nullable String storedEtag) {
}

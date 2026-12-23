package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Levels of folders below a folder, trashed ones included. The view walks the whole subtree, so read it for one
 * folder at a time.
 */
@Table("folder_height")
public record FolderHeight(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("height") Integer height) {
}

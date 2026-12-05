package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Whether a folder has live subfolders the transaction's caller may list. Read-only: it maps a view and is only ever
 * joined to the folder it describes.
 */
@Table(schema = "acl", value = "folder_branch")
public record FolderBranch(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("has_subfolders") Boolean hasSubfolders) {
}

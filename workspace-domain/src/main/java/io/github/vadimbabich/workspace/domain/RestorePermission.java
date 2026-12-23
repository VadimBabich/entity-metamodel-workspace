package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Whether the caller may restore an item. The view walks the folder's path for every row, so read it for one item at
 * a time.
 */
@Table(schema = "acl", value = "restore_permission")
public record RestorePermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("parent_id") Long parentId,
    @Column("visible") Boolean visible,
    @Column("under_trash") Boolean underTrash,
    @Column("can_restore") Boolean canRestore) {
}

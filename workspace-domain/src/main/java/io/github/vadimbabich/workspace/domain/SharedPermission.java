package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * What the transaction's caller may do with one item shared with them: visible, in a folder they may not list.
 * Read-only: it maps a view computed for the caller and joined to the item it describes.
 */
@Table(schema = "acl", value = "shared_permission")
public record SharedPermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("parent_id") Long parentId,
    @Column("visible") Boolean visible,
    @Column("can_list") Boolean canList,
    @Column("can_read") Boolean canRead,
    @Column("can_write") Boolean canWrite,
    @Column("can_delete") Boolean canDelete,
    @Column("can_assign") Boolean canAssign) implements CallerCapabilities {
}

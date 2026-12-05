package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * What the transaction's caller may do with one item below a root folder that browsing reaches. Read-only: it maps a
 * view that is only ever read for one root and joined to the item it describes.
 */
@Table(schema = "acl", value = "subtree_permission")
public record SubtreePermission(
    @Column("root_id") Long rootId,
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

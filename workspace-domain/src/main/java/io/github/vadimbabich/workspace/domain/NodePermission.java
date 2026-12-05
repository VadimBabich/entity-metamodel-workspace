package io.github.vadimbabich.workspace.domain;

import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * What the transaction's caller may do with one item, as the database computes it. Read-only: it maps a view and is
 * only ever joined to the item it describes.
 */
@Table(schema = "acl", value = "node_permission")
public record NodePermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("parent_id") @Nullable Long parentId,
    @Column("visible") Boolean visible,
    @Column("can_list") Boolean canList,
    @Column("can_read") Boolean canRead,
    @Column("can_write") Boolean canWrite,
    @Column("can_delete") Boolean canDelete,
    @Column("can_assign") Boolean canAssign) implements CallerCapabilities {
}

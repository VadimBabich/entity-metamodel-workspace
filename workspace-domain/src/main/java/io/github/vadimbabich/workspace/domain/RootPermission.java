package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Whether the transaction's caller may write under their company's root folder. Read-only: the view holds the
 * caller's own root and no other.
 */
@Table(schema = "acl", value = "root_permission")
public record RootPermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("can_write") Boolean canWrite) {
}

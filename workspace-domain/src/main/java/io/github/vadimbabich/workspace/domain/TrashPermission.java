package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** What the caller would hold on a trashed item once it is live again. */
@Table(schema = "acl", value = "trash_permission")
public record TrashPermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("can_list") Boolean canList,
    @Column("can_read") Boolean canRead,
    @Column("can_write") Boolean canWrite,
    @Column("can_delete") Boolean canDelete,
    @Column("can_assign") Boolean canAssign) implements CallerCapabilities {
}

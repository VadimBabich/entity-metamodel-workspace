package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Whether the caller may trash an item. The view walks everything inside a folder, so read it for one item at a time.
 */
@Table(schema = "acl", value = "removal_permission")
public record RemovalPermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("visible") Boolean visible,
    @Column("can_delete") Boolean canDelete,
    @Column("has_content") Boolean hasContent,
    @Column("can_delete_content") Boolean canDeleteContent) {
}

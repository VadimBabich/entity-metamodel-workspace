package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * An item's depth below its company's root, a top-level folder being at depth 1. Read-only: the view walks up from
 * each item, so read it for one item at a time.
 */
@Table("node_depth")
public record NodeDepth(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("depth") Integer depth) {
}

package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

@Table(schema = "acl", value = "hand_over_permission")
public record HandOverPermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("can_hand_over") Boolean canHandOver) {
}

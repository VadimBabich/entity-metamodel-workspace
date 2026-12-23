package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

@Table(schema = "acl", value = "move_permission")
public record MovePermission(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("can_move") Boolean canMove) {
}

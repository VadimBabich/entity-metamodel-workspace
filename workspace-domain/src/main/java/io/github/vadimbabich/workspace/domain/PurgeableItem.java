package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** A trashed item. Deleting its row removes everything below it as well, through the view's trigger. */
@Table("purgeable_item")
public record PurgeableItem(
    @Id @Column("node_id") Long nodeId,
    @Column("company_id") Long companyId,
    @Column("trashed_at") Instant trashedAt,
    @Column("holds_items") Boolean holdsItems) {
}

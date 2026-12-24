package io.github.vadimbabich.workspace.domain;

import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Belongs to the item, not to a version. */
@Table("item_tag")
public record ItemTag(
    @Id @Column("item_tag_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("node_id") Long nodeId,
    @Column("tag_id") Long tagId,
    @Column("attached_by") String attachedBy) {

  public static ItemTag newlyAttached(long companyId, long nodeId, long tagId, String attacher) {
    return new ItemTag(null, companyId, nodeId, tagId, attacher);
  }
}

package io.github.vadimbabich.workspace.domain;

import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** A company's label, shown as first typed. Names that differ only by case or Unicode form are one tag. */
@Table("tag")
public record Tag(
    @Id @Column("tag_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("name") String name,
    @ReadOnlyProperty @Column("name_key") @Nullable String nameKey,
    @Column("created_by") String createdBy) {

  public static Tag firstUsed(long companyId, String name, String creator) {
    return new Tag(null, companyId, name, null, creator);
  }
}

package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** The bytes a company stores, counted by the database, and its limit. Without a limit the default holds. */
@Table("company_storage")
public record CompanyStorage(
    @Id @Column("company_id") Long companyId,
    @ReadOnlyProperty @Column("used_bytes") long usedBytes,
    @Column("limit_bytes") @Nullable Long limitBytes,
    @Column("changed_by") @Nullable String changedBy,
    @ReadOnlyProperty @Column("changed_at") @Nullable Instant changedAt) {
}

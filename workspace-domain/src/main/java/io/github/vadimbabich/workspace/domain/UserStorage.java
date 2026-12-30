package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * The bytes a user stores in one company, counted by the database, and their limit there. The subject is unique only
 * within a company, so every query names the company too.
 */
@Table("user_storage")
public record UserStorage(
    @Id @Column("sub") String sub,
    @Column("company_id") Long companyId,
    @ReadOnlyProperty @Column("used_bytes") long usedBytes,
    @Column("limit_bytes") @Nullable Long limitBytes,
    @Column("changed_by") @Nullable String changedBy,
    @ReadOnlyProperty @Column("changed_at") @Nullable Instant changedAt) {
}

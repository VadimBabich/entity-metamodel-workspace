package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** A row for every company, defaults filled in. Readable before a transaction names a company. */
@Table("company_storage_figures")
public record CompanyStorageFigures(
    @Id @Column("company_id") Long companyId,
    @Column("used_bytes") long usedBytes,
    @Column("limit_bytes") long limitBytes,
    @Column("users_near_limit") long usersNearLimit) {
}

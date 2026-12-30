package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * The bytes of a user's versions in the trash of one company; no row for a user with none there. The author is unique
 * only within a company, so every query names the company too.
 */
@Table("trashed_usage")
public record TrashedUsage(
    @Id @Column("author") String author,
    @Column("company_id") Long companyId,
    @Column("trashed_bytes") long trashedBytes) {
}

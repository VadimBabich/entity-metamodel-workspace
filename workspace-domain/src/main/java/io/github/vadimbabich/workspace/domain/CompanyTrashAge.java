package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** When a company's oldest trashed item was trashed. Readable before a transaction names a company. */
@Table("company_trash_age")
public record CompanyTrashAge(
    @Id @Column("company_id") Long companyId,
    @Column("oldest_trashed_at") Instant oldestTrashedAt) {
}

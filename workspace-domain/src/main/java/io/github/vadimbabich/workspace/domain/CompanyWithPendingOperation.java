package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Readable before a transaction names a company. */
@Table("company_with_pending_operation")
public record CompanyWithPendingOperation(@Id @Column("company_id") Long companyId) {
}

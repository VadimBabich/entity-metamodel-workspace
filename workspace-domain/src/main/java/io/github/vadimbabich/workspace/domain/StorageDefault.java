package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** The one row with the limits of every company and user without a limit of their own. */
@Table("storage_default")
public record StorageDefault(
    @Id @Column("only_row") Boolean onlyRow,
    @Column("company_bytes") long companyBytes,
    @Column("user_bytes") long userBytes) {
}

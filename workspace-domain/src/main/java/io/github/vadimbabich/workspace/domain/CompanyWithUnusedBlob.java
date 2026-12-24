package io.github.vadimbabich.workspace.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** A company that has bytes to delete. Readable before a transaction names a company. */
@Table("company_with_unused_blob")
public record CompanyWithUnusedBlob(@Id @Column("company_id") Long companyId) {
}

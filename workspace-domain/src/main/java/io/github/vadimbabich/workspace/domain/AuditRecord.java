package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * What one transaction did to one row, or a request that was refused or read the trail. Only a truncation has no
 * company, and only a record from before the transaction numbers were kept has the number 0.
 */
@Table(schema = "audit", value = "record")
public record AuditRecord(
    @Id @Column("record_id") @Nullable Long id,
    @Column("recorded_at") Instant recordedAt,
    @Column("company_id") @Nullable Long companyId,
    @Column("actor") String actor,
    @Column("request_id") @Nullable String requestId,
    @Column("subject") String subject,
    @Column("action") String action,
    @Column("outcome") String outcome,
    @Column("problem_code") @Nullable String problemCode,
    @Column("item_id") @Nullable Long itemId,
    @Column("policy_id") @Nullable Long policyId,
    @Column("affected_subject") @Nullable String affectedSubject,
    @Column("changes") AuditMembers changes,
    @Column("details") AuditMembers details,
    @Column("tx_number") long transactionNumber) {
}

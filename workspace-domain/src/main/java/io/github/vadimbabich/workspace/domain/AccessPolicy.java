package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * A level on one item for the callers who hold the policy's attributes, from 0 (none) to 5 (assign). An item holds at
 * most one policy per set of attributes; a company's default policy has no giver.
 */
@Table(schema = "acl", value = "access_policy")
public record AccessPolicy(
    @Id @Column("access_policy_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("node_id") Long nodeId,
    @Column("attributes") RequiredAttributes attributes,
    @Column("level") Short level,
    @Column("set_by") @Nullable String givenBy,
    @Column("set_at") @Nullable Instant givenAt) {

  public static AccessPolicy newlySet(
      long companyId, long nodeId, RequiredAttributes attributes, short level, String giver) {
    return new AccessPolicy(null, companyId, nodeId, attributes, level, giver, null);
  }
}

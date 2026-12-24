package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * A company's mark that a user is gone from it. The user is named by subject because they need not have a row.
 */
@Table("inactive_user")
public record InactiveUser(
    @Id @Column("inactive_user_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("sub") String sub,
    @Column("marked_by") String markedBy,
    @Column("marked_at") @Nullable Instant markedAt) {

  public static InactiveUser newlyMarked(long companyId, String sub, String administrator) {
    return new InactiveUser(null, companyId, sub, administrator, null);
  }
}

package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Work accepted with 202 and finished later. The item's id is no foreign key, because a purge removes the item. */
@Table("operation")
public record Operation(
    @Id @Column("operation_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("kind") String kind,
    @Column("state") String state,
    @Column("item_id") Long itemId,
    @Column("item_trashed_at") Instant itemTrashedAt,
    @Column("created_by") String createdBy,
    @Column("created_at") @Nullable Instant createdAt,
    @Column("finished_at") @Nullable Instant finishedAt,
    @Column("problem_code") @Nullable String problemCode) {

  public static final String PURGE = "purge";
  public static final String PENDING = "pending";
  public static final String SUCCEEDED = "succeeded";
  public static final String FAILED = "failed";

  /** The database fills the id and the time of acceptance. */
  public static Operation pendingPurgeOf(long companyId, long itemId, Instant itemTrashedAt, String creator) {
    return new Operation(null, companyId, PURGE, PENDING, itemId, itemTrashedAt, creator, null, null, null);
  }
}

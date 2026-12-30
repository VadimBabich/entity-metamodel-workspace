package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.SqlExpr;
import io.github.vadimbabich.workspace.domain.AuditRecord__;
import java.time.Instant;

/** Conditions on an audit record, most of which keep a page on the months and the index it needs. */
public final class AuditConditions {

  private static final String COMES_BEFORE = "({0}, {1}) < ({2}, {3})";
  private static final String UNTIL_NOW = "{0} <= now()";
  private static final String COMES_AFTER = "({0}, {1}) > ({2}, {3})";
  private static final String BELOW_THE_OLDEST_OPEN = "{0} < pg_snapshot_xmin(pg_current_snapshot())::text::bigint";
  private static final String REFUSED = "{0} = 'refused'";

  private AuditConditions() {
  }

  public static Condition isBefore(Instant recordedAt, long recordId) {
    // Not redundant: PostgreSQL skips months by a condition on the time alone, never by the row comparison.
    Condition notLater = AuditRecord__.RECORDED_AT.lte(recordedAt);
    Condition comesBefore =
        SqlExpr.raw(COMES_BEFORE, AuditRecord__.RECORDED_AT, AuditRecord__.ID, recordedAt, recordId);

    return notLater.and(comesBefore);
  }

  /** Always true for a stored record; it lets PostgreSQL skip the months created ahead. */
  public static Condition isNotInTheFuture() {
    return SqlExpr.raw(UNTIL_NOW, AuditRecord__.RECORDED_AT);
  }

  public static Condition isAfter(long transactionNumber, long recordId) {
    return SqlExpr.raw(
        COMES_AFTER, AuditRecord__.TRANSACTION_NUMBER, AuditRecord__.ID, transactionNumber, recordId);
  }

  /** Every transaction below it has ended, so no record can still appear among those that match. */
  public static Condition isBelowTheOldestOpenTransaction() {
    return SqlExpr.raw(BELOW_THE_OLDEST_OPEN, AuditRecord__.TRANSACTION_NUMBER);
  }

  /** What somebody else changed about the user. What they changed about themselves is found by its actor. */
  public static Condition isAChangeByAnotherOf(String subject) {
    Condition madeByTheUser = AuditRecord__.ACTOR.is(subject);

    return AuditRecord__.AFFECTED_SUBJECT.is(subject).and(madeByTheUser.not());
  }

  /** A constant, not a bound value: a generic plan uses the index of refusals only for a constant. */
  public static Condition isRefused() {
    return SqlExpr.raw(REFUSED, AuditRecord__.OUTCOME);
  }
}

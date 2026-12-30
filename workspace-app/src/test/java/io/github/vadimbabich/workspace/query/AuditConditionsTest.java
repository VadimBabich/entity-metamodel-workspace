package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.RenderedStatement;
import io.github.vadimbabich.workspace.domain.AuditRecord;
import io.github.vadimbabich.workspace.domain.AuditRecord__;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.data.r2dbc.dialect.PostgresDialect;
import org.springframework.data.r2dbc.mapping.R2dbcMappingContext;

class AuditConditionsTest {

  private static final Instant LAST_TIME = Instant.parse("2026-11-03T10:15:30.123456Z");
  private static final long LAST_ID = 42;
  private static final String TIME = "\"auditrecord\".\"recorded_at\"";
  private static final String TRANSACTION_NUMBER = "\"auditrecord\".\"tx_number\"";
  private static final String ID = "\"auditrecord\".\"record_id\"";

  private final QueryRenderer renderer = new QueryRenderer(new R2dbcMappingContext(), PostgresDialect.INSTANCE);

  @Test
  void aLaterPageStatesTheTimeAloneBesideTheRowComparison() {
    RenderedStatement statement = renderedWhere(AuditConditions.isBefore(LAST_TIME, LAST_ID));

    assertThat(statement.sql())
        .endsWith(" WHERE (" + TIME + " <= $1) AND ((" + TIME + ", " + ID + ") < ($2, $3))");
    assertThat(statement.values()).containsExactly(LAST_TIME, LAST_TIME, LAST_ID);
  }

  @Test
  void theFirstPageEndsAtTheTimeOfTheRead() {
    RenderedStatement statement = renderedWhere(AuditConditions.isNotInTheFuture());

    assertThat(statement.sql()).endsWith(" WHERE " + TIME + " <= now()");
    assertThat(statement.values()).isEmpty();
  }

  @Test
  void aRefusalIsAskedForByAConstant() {
    RenderedStatement statement = renderedWhere(AuditConditions.isRefused());

    assertThat(statement.sql()).endsWith(" WHERE \"auditrecord\".\"outcome\" = 'refused'");
    assertThat(statement.values()).isEmpty();
  }

  @Test
  void aLaterPageInTheOrderOfTransactionsStartsBehindTheLastRecordRead() {
    RenderedStatement statement = renderedWhere(AuditConditions.isAfter(7, LAST_ID));

    assertThat(statement.sql()).endsWith(" WHERE (" + TRANSACTION_NUMBER + ", " + ID + ") > ($1, $2)");
    assertThat(statement.values()).containsExactly(7L, LAST_ID);
  }

  @Test
  void theOrderOfTransactionsEndsBelowTheOldestOneOpen() {
    RenderedStatement statement = renderedWhere(AuditConditions.isBelowTheOldestOpenTransaction());

    assertThat(statement.sql())
        .endsWith(" WHERE " + TRANSACTION_NUMBER + " < pg_snapshot_xmin(pg_current_snapshot())::text::bigint");
    assertThat(statement.values()).isEmpty();
  }

  @Test
  void aChangeOfAUserByAnotherLeavesOutWhatTheyChangedThemselves() {
    RenderedStatement statement = renderedWhere(AuditConditions.isAChangeByAnotherOf("sub-heidi"));

    assertThat(statement.sql()).endsWith(
        " WHERE (\"auditrecord\".\"affected_subject\" = $1) AND (NOT (\"auditrecord\".\"actor\" = $2))");
    assertThat(statement.values()).containsExactly("sub-heidi", "sub-heidi");
  }

  private RenderedStatement renderedWhere(Condition condition) {
    FluentSelect<AuditRecord> matchingRecords = FluentSelect.from(AuditRecord__.ENTITY)
        .where(condition);

    return renderer.render(matchingRecords);
  }
}

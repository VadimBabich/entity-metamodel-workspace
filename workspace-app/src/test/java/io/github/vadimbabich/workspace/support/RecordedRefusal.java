package io.github.vadimbabich.workspace.support;

import io.r2dbc.spi.Readable;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** The audit row of a refused request, read as the owning role. */
public record RecordedRefusal(
    long companyId,
    String actor,
    @Nullable String requestId,
    String subject,
    String action,
    @Nullable Long itemId,
    String problemCode,
    JsonNode details) {

  private static final String ALL_IN_WRITTEN_ORDER = """
      select company_id, actor, request_id, subject, action, item_id, problem_code, details::text as details
      from audit.record
      where outcome = 'refused'
      order by record_id
      """;

  public static List<RecordedRefusal> allIn(FixtureDatabase fixtures) {
    List<RecordedRefusal> recordedRefusals = fixtures.sql(ALL_IN_WRITTEN_ORDER)
        .map(RecordedRefusal::of)
        .all()
        .collectList()
        .block();

    return Objects.requireNonNull(recordedRefusals);
  }

  private static RecordedRefusal of(Readable row) {
    String detailsJson = Objects.requireNonNull(row.get("details", String.class));

    return new RecordedRefusal(
        Objects.requireNonNull(row.get("company_id", Long.class)),
        Objects.requireNonNull(row.get("actor", String.class)),
        row.get("request_id", String.class),
        Objects.requireNonNull(row.get("subject", String.class)),
        Objects.requireNonNull(row.get("action", String.class)),
        row.get("item_id", Long.class),
        Objects.requireNonNull(row.get("problem_code", String.class)),
        RecordedChange.json(detailsJson));
  }
}

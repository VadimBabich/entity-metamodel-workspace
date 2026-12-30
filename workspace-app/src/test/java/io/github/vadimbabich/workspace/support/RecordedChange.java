package io.github.vadimbabich.workspace.support;

import io.r2dbc.spi.Readable;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** An audit row, read as the owning role: the application role sees one company's rows only. */
public record RecordedChange(
    @Nullable Long companyId,
    String actor,
    @Nullable String requestId,
    String subject,
    String action,
    @Nullable Long itemId,
    @Nullable Long policyId,
    @Nullable String affectedSubject,
    JsonNode changes) {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ALL_IN_WRITTEN_ORDER = """
      select company_id, actor, request_id, subject, action, item_id, policy_id, affected_subject,
             changes::text as changes
      from audit.record
      order by record_id
      """;

  /** A change that affects no user, such as every change of an item. */
  public RecordedChange(
      @Nullable Long companyId, String actor, @Nullable String requestId, String subject, String action,
      @Nullable Long itemId, @Nullable Long policyId, JsonNode changes) {
    this(companyId, actor, requestId, subject, action, itemId, policyId, null, changes);
  }

  public static Mono<List<RecordedChange>> allIn(FixtureDatabase fixtures) {
    return fixtures.sql(ALL_IN_WRITTEN_ORDER)
        .map(RecordedChange::of)
        .all()
        .collectList();
  }

  public static JsonNode json(String text) {
    return JSON.readTree(text);
  }

  private static RecordedChange of(Readable row) {
    String changesJson = Objects.requireNonNull(row.get("changes", String.class));

    return new RecordedChange(
        row.get("company_id", Long.class),
        Objects.requireNonNull(row.get("actor", String.class)),
        row.get("request_id", String.class),
        Objects.requireNonNull(row.get("subject", String.class)),
        Objects.requireNonNull(row.get("action", String.class)),
        row.get("item_id", Long.class),
        row.get("policy_id", Long.class),
        row.get("affected_subject", String.class),
        json(changesJson));
  }
}

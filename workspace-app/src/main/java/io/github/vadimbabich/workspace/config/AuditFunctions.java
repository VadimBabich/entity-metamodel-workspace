package io.github.vadimbabich.workspace.config;

import io.github.vadimbabich.workspace.config.ConversionConfiguration.AuditMembersToJsonConverter;
import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.r2dbc.postgresql.codec.Json;
import io.r2dbc.spi.Parameter;
import io.r2dbc.spi.Parameters;
import io.r2dbc.spi.Readable;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;

/** Calls the functions of the audit trail. They run as their owner: the application may only read the trail. */
public class AuditFunctions {

  private static final String READ_OF_THE_TRAIL = "select audit.record_read(:details)";
  private static final String REFUSED_REQUEST = """
      select audit.record_refusal(:problemCode, :action, :itemId, :inTrash, :details, :requestId, :companyAlias,
                                  :tokenSubject)
      """;
  private static final String CREATED_MONTH = "select audit.create_next_missing_month()";
  private static final String DROPPED_MONTH = "select audit.drop_oldest_month_before(:firstKept)";
  private static final String MONTHS_AHEAD = "select audit.months_ahead()";

  private final DatabaseClient databaseClient;

  AuditFunctions(DatabaseClient databaseClient) {
    this.databaseClient = databaseClient;
  }

  public Mono<Void> recordRead(AuditMembers details) {
    Json storedDetails = AuditMembersToJsonConverter.INSTANCE.convert(details);

    return databaseClient.sql(READ_OF_THE_TRAIL)
        .bind("details", storedDetails)
        .then();
  }

  /**
   * Records the refusal of a request, unless it is a 404 that hides no item; the database does not say which it was.
   * The request id, company alias and token subject count only when this transaction names no caller.
   */
  public Mono<Void> recordRefusal(Refusal refusal) {
    Json storedDetails = AuditMembersToJsonConverter.INSTANCE.convert(refusal.details());

    return databaseClient.sql(REFUSED_REQUEST)
        .bind("problemCode", refusal.problemCode())
        .bind("action", refusal.action())
        .bind("itemId", idOrNull(refusal.itemId()))
        .bind("inTrash", refusal.inTrash())
        .bind("details", storedDetails)
        .bind("requestId", refusal.requestId())
        .bind("companyAlias", refusal.companyAlias())
        .bind("tokenSubject", refusal.tokenSubject())
        .then();
  }

  /** The first day of the created month, empty when the current month and the 119 after it exist. */
  public Mono<LocalDate> createNextMissingMonth() {
    return databaseClient.sql(CREATED_MONTH)
        .map(AuditFunctions::firstDayOfTheMonth)
        .one()
        .flatMap(Mono::justOrEmpty);
  }

  /**
   * The first day of the dropped month, empty when no month ends by that date. Fails for a date later than one month ago,
   * and when an open change keeps the trail longer than the function waits.
   */
  public Mono<LocalDate> dropOldestMonthBefore(LocalDate firstKept) {
    return databaseClient.sql(DROPPED_MONTH)
        .bind("firstKept", firstKept)
        .map(AuditFunctions::firstDayOfTheMonth)
        .one()
        .flatMap(Mono::justOrEmpty);
  }

  /** Counts only the months without a gap after the current one. */
  public Mono<Integer> monthsAhead() {
    return databaseClient.sql(MONTHS_AHEAD)
        .map(row -> Objects.requireNonNull(row.get(0, Integer.class)))
        .one();
  }

  private static Optional<LocalDate> firstDayOfTheMonth(Readable row) {
    return Optional.ofNullable(row.get(0, LocalDate.class));
  }

  private static Parameter idOrNull(Optional<Long> itemId) {
    if (itemId.isEmpty()) {
      return Parameters.in(Long.class);
    }

    return Parameters.in(itemId.get());
  }

  /** The request id is empty outside a trace. */
  public record Refusal(
      String problemCode,
      String action,
      Optional<Long> itemId,
      boolean inTrash,
      AuditMembers details,
      String requestId,
      String companyAlias,
      String tokenSubject) {
  }
}

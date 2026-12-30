package io.github.vadimbabich.workspace.config;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;

/** Calls the function that corrects a company's storage counters. It runs as its owner, past row security. */
public class StorageCounterRepair {

  private static final String REPAIR_OF_A_COMPANY = """
      select subject, recorded_bytes, actual_bytes from repair_storage_counters(:companyId)
      """;

  private final DatabaseClient databaseClient;

  StorageCounterRepair(DatabaseClient databaseClient) {
    this.databaseClient = databaseClient;
  }

  /** Every upload of the company waits until the transaction ends. */
  public Mono<List<CorrectedCounter>> repairCounters(long companyId) {
    return databaseClient.sql(REPAIR_OF_A_COMPANY)
        .bind("companyId", companyId)
        .map(row -> new CorrectedCounter(
            Optional.ofNullable(row.get("subject", String.class)),
            Objects.requireNonNull(row.get("recorded_bytes", Long.class)),
            Objects.requireNonNull(row.get("actual_bytes", Long.class))))
        .all()
        .collectList();
  }

  /** The subject is empty for the company's own counter. */
  public record CorrectedCounter(Optional<String> subject, long recordedBytes, long actualBytes) {
  }
}

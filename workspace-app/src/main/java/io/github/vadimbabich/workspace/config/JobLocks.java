package io.github.vadimbabich.workspace.config;

import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;

/** Lets one instance at a time do a job. Two-number keys never meet a company's one-number lock. */
public class JobLocks {

  private static final String TAKEN_UNLESS_HELD_ELSEWHERE = "select pg_try_advisory_xact_lock(:jobFamily, :job)";

  private static final String IDLE_TIMEOUT_SWITCHED_OFF =
      "select set_config('idle_in_transaction_session_timeout', '0', true)";

  private final DatabaseClient databaseClient;

  JobLocks(DatabaseClient databaseClient) {
    this.databaseClient = databaseClient;
  }

  /** False when another transaction holds the lock; once taken, it lasts until this transaction ends. */
  public Mono<Boolean> takenUnlessHeldElsewhere(int jobFamily, int job) {
    return databaseClient.sql(TAKEN_UNLESS_HELD_ELSEWHERE)
        .bind("jobFamily", jobFamily)
        .bind("job", job)
        .map(row -> Boolean.TRUE.equals(row.get(0, Boolean.class)))
        .one();
  }

  /** For this transaction only: a job that holds its lock while it waits for another service would be cut off. */
  public Mono<Void> idleTimeoutSwitchedOff() {
    return databaseClient.sql(IDLE_TIMEOUT_SWITCHED_OFF).then();
  }
}

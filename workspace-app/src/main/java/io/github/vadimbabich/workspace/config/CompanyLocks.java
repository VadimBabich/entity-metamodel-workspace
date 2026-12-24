package io.github.vadimbabich.workspace.config;

import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;

public class CompanyLocks {

  private static final String EXCLUSIVE_UNTIL_THE_TRANSACTION_ENDS = "select pg_advisory_xact_lock(:companyId)";
  private static final String SHARED_UNTIL_THE_TRANSACTION_ENDS = "select pg_advisory_xact_lock_shared(:companyId)";
  private static final String TAGS_UNTIL_THE_TRANSACTION_ENDS = "select company_tags_lock(:companyId)";

  private final DatabaseClient databaseClient;

  CompanyLocks(DatabaseClient databaseClient) {
    this.databaseClient = databaseClient;
  }

  public Mono<Void> exclusiveOn(long companyId) {
    return heldOn(companyId, EXCLUSIVE_UNTIL_THE_TRANSACTION_ENDS);
  }

  public Mono<Void> sharedOn(long companyId) {
    return heldOn(companyId, SHARED_UNTIL_THE_TRANSACTION_ENDS);
  }

  /** Independent of the two locks above. */
  public Mono<Void> exclusiveOnTheTagsOf(long companyId) {
    return heldOn(companyId, TAGS_UNTIL_THE_TRANSACTION_ENDS);
  }

  private Mono<Void> heldOn(long companyId, String lockStatement) {
    return databaseClient.sql(lockStatement)
        .bind("companyId", companyId)
        .then();
  }
}

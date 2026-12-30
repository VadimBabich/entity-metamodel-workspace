package io.github.vadimbabich.workspace.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.r2dbc.postgresql.api.PostgresqlException;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.R2dbcException;
import io.r2dbc.spi.Statement;
import java.util.OptionalLong;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

// Settings are local to the transaction, so a pooled connection carries nothing into the next one.
class CallerSettingsTransactionManager extends R2dbcTransactionManager {

  private static final String APPLY_CALLER_SETTINGS = """
      select set_config('workspace.caller', $1, true),
             set_config('workspace.company_id', $2, true),
             set_config('workspace.attributes', $3, true),
             set_config('workspace.role_level', $4, true),
             set_config('workspace.request_id', $5, true),
             set_config('workspace.stands_in', $6, true)
      """;

  private static final String STORAGE_LIMIT_REACHED = "QT001";

  private final transient CallerSettingsSource callers;
  private final transient Tracer tracer;
  private final transient JsonMapper json;

  CallerSettingsTransactionManager(
      ConnectionFactory connectionFactory, CallerSettingsSource callers, Tracer tracer, JsonMapper json) {
    super(connectionFactory);
    this.callers = callers;
    this.tracer = tracer;
    this.json = json;
  }

  @Override
  protected Mono<Void> prepareTransactionalConnection(Connection connection, TransactionDefinition definition) {
    Mono<Void> callerApplied = callers.currentCaller()
        .flatMap(caller -> applied(connection, caller));

    return super.prepareTransactionalConnection(connection, definition)
        .then(callerApplied);
  }

  // The database charges new versions as the transaction commits, so its refusal reaches no service method. Spring
  // would report it as a lost connection.
  @Override
  protected RuntimeException translateException(String task, R2dbcException failure) {
    boolean storageLimitReached = STORAGE_LIMIT_REACHED.equals(failure.getSqlState());

    if (storageLimitReached && failure instanceof PostgresqlException databaseError) {
      String refusedChargeJson = databaseError.getErrorDetails().getDetail().orElseThrow();
      RefusedCharge refusedCharge = json.readValue(refusedChargeJson, RefusedCharge.class);

      return refusedCharge.asException(failure);
    }

    return super.translateException(task, failure);
  }

  private Mono<Void> applied(Connection connection, CallerSettings caller) {
    Statement callerSettings = connection.createStatement(APPLY_CALLER_SETTINGS)
        .bind("$1", caller.sub())
        .bind("$2", Long.toString(caller.companyId()))
        .bind("$3", caller.attributesJson())
        .bind("$4", Integer.toString(caller.roleLevel()))
        .bind("$5", currentTraceId())
        .bind("$6", Boolean.toString(caller.standsIn()));

    return Mono.from(callerSettings.execute())
        .flatMap(execution -> Mono.from(execution.getRowsUpdated()))
        .then();
  }

  private String currentTraceId() {
    Span currentSpan = tracer.currentSpan();

    if (currentSpan == null) {
      return "";
    }

    return currentSpan.context().traceId();
  }

  // What V43__storage_usage.sql writes into the error's detail.
  private record RefusedCharge(StorageQuotaExceededException.Scope scope, long limit, long used, long requested) {

    private StorageQuotaExceededException asException(R2dbcException failure) {
      return new StorageQuotaExceededException(scope, limit, used, OptionalLong.of(requested), failure);
    }
  }
}

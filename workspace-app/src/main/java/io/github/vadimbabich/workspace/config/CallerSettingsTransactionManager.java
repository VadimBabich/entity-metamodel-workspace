package io.github.vadimbabich.workspace.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Statement;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import reactor.core.publisher.Mono;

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

  private final transient CallerSettingsSource callers;
  private final transient Tracer tracer;

  CallerSettingsTransactionManager(ConnectionFactory connectionFactory, CallerSettingsSource callers, Tracer tracer) {
    super(connectionFactory);
    this.callers = callers;
    this.tracer = tracer;
  }

  @Override
  protected Mono<Void> prepareTransactionalConnection(Connection connection, TransactionDefinition definition) {
    Mono<Void> callerApplied = callers.currentCaller()
        .flatMap(caller -> applied(connection, caller));

    return super.prepareTransactionalConnection(connection, definition)
        .then(callerApplied);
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
}

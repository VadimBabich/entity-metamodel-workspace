package io.github.vadimbabich.workspace.config;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import reactor.core.publisher.Mono;

// Settings are local to the transaction, so the access views see who asks and a pooled connection carries
// nothing into the next one.
class CallerSettingsTransactionManager extends R2dbcTransactionManager {

  private static final String APPLY_CALLER_SETTINGS = """
      select set_config('workspace.caller', $1, true),
             set_config('workspace.company_id', $2, true),
             set_config('workspace.attributes', $3, true),
             set_config('workspace.role_level', $4, true)
      """;

  private final transient CallerSettingsSource callers;

  CallerSettingsTransactionManager(ConnectionFactory connectionFactory, CallerSettingsSource callers) {
    super(connectionFactory);
    this.callers = callers;
  }

  @Override
  protected Mono<Void> prepareTransactionalConnection(Connection connection, TransactionDefinition definition) {
    Mono<Void> callerApplied = callers.currentCaller()
        .flatMap(caller -> applied(connection, caller));

    return super.prepareTransactionalConnection(connection, definition).then(callerApplied);
  }

  private static Mono<Void> applied(Connection connection, CallerSettings caller) {
    return Mono.from(connection.createStatement(APPLY_CALLER_SETTINGS)
            .bind("$1", caller.sub())
            .bind("$2", Long.toString(caller.companyId()))
            .bind("$3", caller.attributesJson())
            .bind("$4", Integer.toString(caller.roleLevel()))
            .execute())
        .flatMap(execution -> Mono.from(execution.getRowsUpdated()))
        .then();
  }
}

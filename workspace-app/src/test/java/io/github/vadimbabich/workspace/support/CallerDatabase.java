package io.github.vadimbabich.workspace.support;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Readable;
import java.util.Map;
import java.util.function.Function;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reads as the application role inside a transaction that carries a caller's settings, without the application: the
 * access definitions are tested on their own before a service uses them.
 */
public final class CallerDatabase {

  private final DatabaseClient applicationRoleClient;
  private final TransactionalOperator inTransaction;

  CallerDatabase(String r2dbcUrl) {
    String pooledUrl = r2dbcUrl.replace("r2dbc:", "r2dbc:pool:");
    ConnectionFactoryOptions applicationRoleOptions = ConnectionFactoryOptions.parse(pooledUrl)
        .mutate()
        .option(ConnectionFactoryOptions.USER, TestDatabase.APPLICATION_ROLE)
        .option(ConnectionFactoryOptions.PASSWORD, TestDatabase.APPLICATION_PASSWORD)
        .build();
    ConnectionFactory applicationRoleConnections = ConnectionFactories.get(applicationRoleOptions);

    this.applicationRoleClient = DatabaseClient.create(applicationRoleConnections);
    this.inTransaction = TransactionalOperator.create(new R2dbcTransactionManager(applicationRoleConnections));
  }

  public <T> Flux<T> readAs(CallerSettings caller, String query, Function<Readable, T> rowMapping) {
    Map<String, String> settings = settingsOf(
        caller.sub(), caller.companyId(), caller.attributesJson(), Integer.toString(caller.roleLevel()));

    return readWithSettings(settings, query, rowMapping);
  }

  public static Map<String, String> settingsOf(String sub, long companyId, String attributesJson, String roleLevel) {
    return Map.of(
        "workspace.caller", sub,
        "workspace.company_id", Long.toString(companyId),
        "workspace.attributes", attributesJson,
        "workspace.role_level", roleLevel);
  }

  public <T> Flux<T> readWithSettings(Map<String, String> settings, String query, Function<Readable, T> rowMapping) {
    Flux<Void> settingsApplied = Flux.fromIterable(settings.entrySet())
        .concatMap(this::applied);
    Flux<T> rows = applicationRoleClient.sql(query)
        .map(rowMapping)
        .all();

    return settingsApplied.thenMany(rows).as(inTransaction::transactional);
  }

  private Mono<Void> applied(Map.Entry<String, String> setting) {
    return applicationRoleClient.sql("select set_config(:name, :value, true)")
        .bind("name", setting.getKey())
        .bind("value", setting.getValue())
        .then();
  }
}

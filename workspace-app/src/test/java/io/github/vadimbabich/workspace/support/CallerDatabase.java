package io.github.vadimbabich.workspace.support;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Readable;
import java.util.HashMap;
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
    ConnectionFactory applicationRoleConnections = pooledApplicationRoleConnections(r2dbcUrl);

    this.applicationRoleClient = DatabaseClient.create(applicationRoleConnections);
    this.inTransaction = TransactionalOperator.create(new R2dbcTransactionManager(applicationRoleConnections));
  }

  public static Map<String, String> settingsOf(String sub, long companyId, String attributesJson, String roleLevel) {
    return Map.of(
        "workspace.caller", sub,
        "workspace.company_id", Long.toString(companyId),
        "workspace.attributes", attributesJson,
        "workspace.role_level", roleLevel);
  }

  public <T> Flux<T> readAs(CallerSettings caller, String query, Function<Readable, T> rowMapping) {
    String roleLevel = Integer.toString(caller.roleLevel());
    Map<String, String> settings =
        new HashMap<>(settingsOf(caller.sub(), caller.companyId(), caller.attributesJson(), roleLevel));

    settings.put("workspace.stands_in", Boolean.toString(caller.standsIn()));

    return readWithSettings(settings, query, rowMapping);
  }

  public <T> Flux<T> readWithSettings(Map<String, String> settings, String query, Function<Readable, T> rowMapping) {
    Flux<T> rows = rowsAfterSettings(settings, query, rowMapping);

    return rows.as(inTransaction::transactional);
  }

  /** Runs a statement on the reads' connection first, so that the reads see what it leaves in the session. */
  public <T> Flux<T> readAfter(
      String preparation, Map<String, String> settings, String query, Function<Readable, T> rowMapping) {
    Mono<Void> preparationRun = applicationRoleClient.sql(preparation).then();
    Flux<T> rows = rowsAfterSettings(settings, query, rowMapping);

    return preparationRun.thenMany(rows).as(inTransaction::transactional);
  }

  private <T> Flux<T> rowsAfterSettings(Map<String, String> settings, String query, Function<Readable, T> rowMapping) {
    Flux<Void> settingsApplied = Flux.fromIterable(settings.entrySet())
        .concatMap(this::applySetting);
    Flux<T> rows = applicationRoleClient.sql(query)
        .map(rowMapping)
        .all();

    return settingsApplied.thenMany(rows);
  }

  private Mono<Void> applySetting(Map.Entry<String, String> setting) {
    return applicationRoleClient.sql("select set_config(:name, :value, true)")
        .bind("name", setting.getKey())
        .bind("value", setting.getValue())
        .then();
  }

  private static ConnectionFactory pooledApplicationRoleConnections(String r2dbcUrl) {
    String pooledUrl = r2dbcUrl.replace("r2dbc:", "r2dbc:pool:");
    ConnectionFactoryOptions applicationRoleOptions = ConnectionFactoryOptions.parse(pooledUrl)
        .mutate()
        .option(ConnectionFactoryOptions.USER, TestDatabase.APPLICATION_ROLE)
        .option(ConnectionFactoryOptions.PASSWORD, TestDatabase.APPLICATION_PASSWORD)
        .build();

    return ConnectionFactories.get(applicationRoleOptions);
  }
}

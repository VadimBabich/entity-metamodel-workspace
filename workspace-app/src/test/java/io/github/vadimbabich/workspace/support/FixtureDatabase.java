package io.github.vadimbabich.workspace.support;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Result;
import java.util.Map;
import java.util.Objects;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public final class FixtureDatabase {

  public static final String EVERYONE = "{}";
  public static final int LEVEL_NONE = 0;
  public static final int LEVEL_READ = 2;

  private final ConnectionFactory migrationRoleConnections;
  private final DatabaseClient migrationRoleClient;

  FixtureDatabase(String r2dbcUrl) {
    ConnectionFactoryOptions migrationRoleOptions = ConnectionFactoryOptions.parse(r2dbcUrl).mutate()
        .option(ConnectionFactoryOptions.USER, TestDatabase.MIGRATION_ROLE)
        .option(ConnectionFactoryOptions.PASSWORD, TestDatabase.MIGRATION_PASSWORD)
        .build();

    this.migrationRoleConnections = ConnectionFactories.get(migrationRoleOptions);
    this.migrationRoleClient = DatabaseClient.create(migrationRoleConnections);
  }

  public GenericExecuteSpec sql(String statement) {
    return migrationRoleClient.sql(statement);
  }

  /** A connection of its own, for a test that holds a transaction open beside another. */
  public Mono<Connection> openConnection() {
    return Mono.from(migrationRoleConnections.create());
  }

  public static Mono<Void> execute(Connection connection, String statement) {
    return Flux.from(connection.createStatement(statement).execute())
        .concatMap(Result::getRowsUpdated)
        .then();
  }

  public static Mono<Void> close(Connection connection) {
    return Mono.from(connection.close());
  }

  public Mono<Void> deleteAllRows() {
    return migrationRoleClient.sql("""
            truncate version, blob, acl.access_policy, app_user, node, company restart identity
            """)
        .then();
  }

  /** The id of a company's item, by name; the root, which has no name, is {@link #rootOf(String)}. */
  public long idOf(String companyAlias, String itemName) {
    return longSelectedBy("""
        select node.node_id from node join company using (company_id)
        where company.alias = :alias and node.name = :name and node.parent_id is not null
        """, Map.of("alias", companyAlias, "name", itemName));
  }

  public long rootOf(String companyAlias) {
    return longSelectedBy("""
        select node.node_id from node join company using (company_id)
        where company.alias = :alias and node.parent_id is null
        """, Map.of("alias", companyAlias));
  }

  public void writeDefaultPolicy(String companyAlias) {
    run("select acl.write_default_policy(company_id) from company where alias = '%s'".formatted(companyAlias));
  }

  public void seedAcme() {
    deleteAllRows().block();
    run("insert into company (alias, name) values ('acme', 'Acme')");
    writeDefaultPolicy(TestCallers.ACME);
  }

  /** Deletes every row first, so Acme and its one folder are all the database holds. */
  public long seedAcmeWithFolder(String folderName) {
    seedAcme();
    insertChildren(rootOf(TestCallers.ACME), "kind_rank, name", "(0, '%s')".formatted(folderName));

    return idOf(TestCallers.ACME, folderName);
  }

  /** Children of a folder of the first company; each row is written from its kind on, as the columns name it. */
  public void insertChildren(long parentId, String columnsFromKindRank, String rowsFromKindRank) {
    String rows = rowsFromKindRank.strip()
        .replaceAll("\\((?=[01],)", "(1, %d, 'seed', 'seed', ".formatted(parentId));

    run("insert into node (company_id, parent_id, created_by, owner, " + columnsFromKindRank + ") values " + rows);
  }

  public void writePolicy(long nodeId, String attributesJson, int level) {
    run("""
        insert into acl.access_policy (company_id, node_id, attributes, level)
        select company_id, node_id, '%s', %d from node where node_id = %d
        """.formatted(attributesJson, level, nodeId));
  }

  /** The file must belong to the first company; each version gets a blob of its own. */
  public long writeVersion(long fileId, String storageKey, long sizeBytes, String createdAt) {
    run("""
        with stored as (insert into blob (company_id, storage_key) values (1, '%s') returning blob_id)
        insert into version (company_id, node_id, blob_id, size_bytes, author, created_at)
        select 1, %d, blob_id, %d, 'seed', '%s' from stored
        """.formatted(storageKey, fileId, sizeBytes, createdAt));

    return longSelectedBy("select max(version_id) from version", Map.of());
  }

  public long appUserIdOf(String subject) {
    return longSelectedBy("select app_user_id from app_user where sub = :sub", Map.of("sub", subject));
  }

  public void run(String statement) {
    migrationRoleClient.sql(statement).then().block();
  }

  public long longSelectedBy(String query, Map<String, String> parameters) {
    GenericExecuteSpec selection = migrationRoleClient.sql(query);

    for (Map.Entry<String, String> parameter : parameters.entrySet()) {
      selection = selection.bind(parameter.getKey(), parameter.getValue());
    }

    Long id = selection.map(row -> Objects.requireNonNull(row.get(0, Long.class))).one().block();
    return Objects.requireNonNull(id, () -> "no row for " + parameters);
  }
}

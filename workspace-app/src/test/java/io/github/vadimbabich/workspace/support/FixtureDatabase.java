package io.github.vadimbabich.workspace.support;

import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import java.util.Map;
import java.util.Objects;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec;
import reactor.core.publisher.Mono;

public final class FixtureDatabase {

  private final DatabaseClient migrationRoleClient;

  FixtureDatabase(String r2dbcUrl) {
    ConnectionFactoryOptions migrationRoleOptions = ConnectionFactoryOptions.parse(r2dbcUrl).mutate()
        .option(ConnectionFactoryOptions.USER, TestDatabase.MIGRATION_ROLE)
        .option(ConnectionFactoryOptions.PASSWORD, TestDatabase.MIGRATION_PASSWORD)
        .build();
    ConnectionFactory migrationRoleConnections = ConnectionFactories.get(migrationRoleOptions);

    this.migrationRoleClient = DatabaseClient.create(migrationRoleConnections);
  }

  public GenericExecuteSpec sql(String statement) {
    return migrationRoleClient.sql(statement);
  }

  public Mono<Void> deleteAllRows() {
    return migrationRoleClient.sql("""
            truncate acl.access_policy, app_user, node, company restart identity
            """)
        .then();
  }

  /** The id of a company's item, by name; the root, which has no name, is {@link #rootOf(String)}. */
  public long idOf(String companyAlias, String itemName) {
    return idSelectedBy("""
        select node.node_id from node join company using (company_id)
        where company.alias = :alias and node.name = :name and node.parent_id is not null
        """, Map.of("alias", companyAlias, "name", itemName));
  }

  public long rootOf(String companyAlias) {
    return idSelectedBy("""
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

  /** Acme alone, with its default policy and one top-level folder; answers the folder's id. */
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

  public void run(String statement) {
    migrationRoleClient.sql(statement).then().block();
  }

  private long idSelectedBy(String query, Map<String, String> parameters) {
    GenericExecuteSpec selection = migrationRoleClient.sql(query);

    for (Map.Entry<String, String> parameter : parameters.entrySet()) {
      selection = selection.bind(parameter.getKey(), parameter.getValue());
    }

    Long id = selection.map(row -> Objects.requireNonNull(row.get(0, Long.class))).one().block();
    return Objects.requireNonNull(id, () -> "no item for " + parameters);
  }
}

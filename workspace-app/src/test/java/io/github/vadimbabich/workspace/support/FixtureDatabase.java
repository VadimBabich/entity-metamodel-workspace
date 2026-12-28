package io.github.vadimbabich.workspace.support;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Result;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import reactor.util.function.Tuple2;

public final class FixtureDatabase {

  public static final String EVERYONE = "{}";
  public static final int LEVEL_NONE = 0;
  public static final int LEVEL_LIST = 1;
  public static final int LEVEL_READ = 2;
  public static final int LEVEL_WRITE = 3;
  public static final int LEVEL_DELETE = 4;
  public static final int LEVEL_ASSIGN = 5;

  private static final Duration LONGEST_WAIT_FOR_AN_ANSWER = Duration.ofSeconds(30);
  private static final String RECORDED_CHANGES_FORGOTTEN = "delete from audit.record";

  private final ConnectionFactory migrationRoleConnections;
  private final DatabaseClient migrationRoleClient;

  FixtureDatabase(String r2dbcUrl) {
    ConnectionFactoryOptions migrationRoleOptions = ConnectionFactoryOptions.parse(r2dbcUrl).mutate()
        .option(ConnectionFactoryOptions.USER, TestDatabase.MIGRATION_ROLE)
        .option(ConnectionFactoryOptions.PASSWORD, TestDatabase.MIGRATION_PASSWORD)
        .build();

    this.migrationRoleConnections = ConnectionFactories.get(migrationRoleOptions);
    this.migrationRoleClient = DatabaseClient.create(pooled(migrationRoleOptions));
  }

  public GenericExecuteSpec sql(String statement) {
    return migrationRoleClient.sql(statement);
  }

  /** A session of its own, outside the pool: what the test leaves in it reaches no other test. */
  public Mono<Connection> openConnection() {
    return Mono.from(migrationRoleConnections.create());
  }

  // Almost every test seeds through several statements, and a login for each would take longer than the statements.
  private static ConnectionFactory pooled(ConnectionFactoryOptions connectionOptions) {
    ConnectionFactoryOptions pooledOptions = connectionOptions.mutate()
        .option(ConnectionFactoryOptions.DRIVER, "pool")
        .option(ConnectionFactoryOptions.PROTOCOL, "postgresql")
        .build();

    return ConnectionFactories.get(pooledOptions);
  }

  public static Mono<Void> execute(Connection connection, String statement) {
    return Flux.from(connection.createStatement(statement).execute())
        .concatMap(Result::getRowsUpdated)
        .then();
  }

  public static Mono<Void> close(Connection connection) {
    return Mono.from(connection.close());
  }

  /**
   * Runs the request against a transaction that holds the statement open, takes the step once the request waits for a
   * lock, then rolls back.
   */
  public <T> Mono<T> answeredOnceTheOtherRolledBack(
      String heldStatement, Mono<Void> stepWhileTheRequestWaits, Callable<T> blockingRequest) {
    return Mono.usingWhen(
        openConnection(),
        other -> answeredBehind(
            other, heldStatement, stepWhileTheRequestWaits, Mono.from(other.rollbackTransaction()), blockingRequest),
        FixtureDatabase::close);
  }

  /** As {@link #answeredOnceTheOtherRolledBack}, but the other transaction commits. */
  public <T> Mono<T> answeredOnceTheOtherCommitted(String heldStatement, Callable<T> blockingRequest) {
    return Mono.usingWhen(
        openConnection(),
        other -> answeredBehind(
            other, heldStatement, Mono.empty(), Mono.from(other.commitTransaction()), blockingRequest),
        FixtureDatabase::close);
  }

  private <T> Mono<T> answeredBehind(
      Connection other, String heldStatement, Mono<Void> stepWhileTheRequestWaits, Mono<Void> otherEnded,
      Callable<T> blockingRequest) {
    Mono<Void> statementHeldOpen = Mono.from(other.beginTransaction())
        .then(execute(other, heldStatement));
    Mono<T> waitingRequest = Mono.fromCallable(blockingRequest)
        .subscribeOn(Schedulers.boundedElastic());
    Mono<Boolean> otherEndedOnceTheRequestWaits = aLockWaitedFor()
        .then(stepWhileTheRequestWaits)
        .then(otherEnded)
        .thenReturn(true);

    return statementHeldOpen.then(Mono.zip(waitingRequest, otherEndedOnceTheRequestWaits))
        .map(Tuple2::getT1);
  }

  public static <T> void expectAnswer(Mono<T> answer, T expected) {
    StepVerifier.create(answer)
        .expectNext(expected)
        .expectComplete()
        .verify(LONGEST_WAIT_FOR_AN_ANSWER);
  }

  public static <T> void expectAnswerThat(Mono<T> answer, Consumer<T> requirements) {
    StepVerifier.create(answer)
        .assertNext(requirements)
        .expectComplete()
        .verify(LONGEST_WAIT_FOR_AN_ANSWER);
  }

  /** The lock an update of the row takes. A stronger one would also hold back a policy's foreign-key check. */
  public static String rowHeldAsAnUpdateHoldsIt(long itemId) {
    return "select 1 from node where node_id = %d for no key update".formatted(itemId);
  }

  public static String trashing(long itemId) {
    return "update node set deleted_at = now() where node_id = " + itemId;
  }

  public static String fileByAnother(long folderId, String name) {
    return """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 1, '%s', 'seed', 'seed')
        """.formatted(folderId, name);
  }

  public static String markingInactive(String subject, String administrator) {
    return "insert into inactive_user (company_id, sub, marked_by) values (1, '%s', '%s')"
        .formatted(subject, administrator);
  }

  /** Reads pg_locks, because this role sees no other session's wait elsewhere. */
  public Mono<Void> aLockWaitedFor() {
    // A poll slower than the interval would leave a tick unrequested, which interval answers with an error.
    return Flux.interval(Duration.ofMillis(20))
        .onBackpressureDrop()
        .concatMap(_ -> locksWaitedFor())
        .filter(waitedLocks -> waitedLocks > 0)
        .next()
        .timeout(Duration.ofSeconds(10))
        .then();
  }

  private Mono<Long> locksWaitedFor() {
    return migrationRoleClient.sql("select count(*) from pg_locks where not granted")
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one();
  }

  /** The audit records go last: the truncation of an audited table writes one. */
  public Mono<Void> deleteAllRows() {
    Mono<Void> tablesEmptied = migrationRoleClient.sql("""
            truncate operation, item_tag, tag, rendition, version, blob, acl.access_policy, inactive_user, app_user, node,
              company restart identity
            """)
        .then();
    Mono<Void> recordsForgotten = migrationRoleClient.sql(RECORDED_CHANGES_FORGOTTEN).then();

    return tablesEmptied.then(recordsForgotten);
  }

  public void forgetRecordedChanges() {
    run(RECORDED_CHANGES_FORGOTTEN);
  }

  public void trash(long itemId) {
    run(trashing(itemId));
  }

  public void markInactive(String subject) {
    run(markingInactive(subject, "administrator"));
  }

  public void ownedBy(long itemId, String subject) {
    run("update node set owner = '%s' where node_id = %d".formatted(subject, itemId));
  }

  public boolean isTrashed(long itemId) {
    return rowsOf("node where deleted_at is not null and node_id = " + itemId) > 0;
  }

  public long rowsOf(String tableAndCondition) {
    return longSelectedBy("select count(*) from " + tableAndCondition, Map.of());
  }

  public long companyIdOf(String companyAlias) {
    return longSelectedBy("select company_id from company where alias = :alias", Map.of("alias", companyAlias));
  }

  /** The root has no name: use {@link #rootOf(String)}. */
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

  /** Without the default policy, which only some tests want. */
  public void insertGlobex() {
    run("insert into company (alias, name) values ('globex', 'Globex')");
  }

  /** Deletes every row first. */
  public long seedAcmeWithFolder(String folderName) {
    seedAcme();
    insertChildren(rootOf(TestCallers.ACME), "kind_rank, name", "(0, '%s')".formatted(folderName));

    return idOf(TestCallers.ACME, folderName);
  }

  /** The folder must belong to the first company. Columns and rows start at the kind. */
  public void insertChildren(long parentId, String columnsFromKindRank, String rowsFromKindRank) {
    String rows = rowsFromKindRank.strip()
        .replaceAll("\\((?=[01],)", "(1, %d, 'seed', 'seed', ".formatted(parentId));

    run("insert into node (company_id, parent_id, created_by, owner, " + columnsFromKindRank + ") values " + rows);
  }

  public void writePolicy(long nodeId, String attributesJson, int level) {
    policyWritten(nodeId, attributesJson, level).block();
  }

  public Mono<Void> policyWritten(long nodeId, String attributesJson, int level) {
    return migrationRoleClient.sql("""
            insert into acl.access_policy (company_id, node_id, attributes, level)
            select company_id, node_id, '%s', %d from node where node_id = %d
            """.formatted(attributesJson, level, nodeId))
        .then();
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

  /** Undo it with {@link #allowDeletingVersions()}: the trigger outlives the rows. */
  public void refuseDeletingVersions() {
    refuseDeletingVersions(SqlStates.RAISED_EXCEPTION);
  }

  public void refuseDeletingVersions(String sqlState) {
    run("""
        create function refused_by_the_test() returns trigger language plpgsql as $$
        begin
          raise exception 'refused by the test' using errcode = '%s';
        end
        $$
        """.formatted(sqlState));
    run("""
        create trigger refused_by_the_test before delete on version
          for each row execute function refused_by_the_test()
        """);
  }

  public void allowDeletingVersions() {
    run("drop trigger if exists refused_by_the_test on version");
    run("drop function if exists refused_by_the_test()");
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

    Long selected = selection
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one()
        .block();

    return Objects.requireNonNull(selected, () -> "no row for " + parameters);
  }
}

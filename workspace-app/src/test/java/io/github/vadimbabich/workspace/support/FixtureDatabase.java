package io.github.vadimbabich.workspace.support;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.Result;
import java.time.Duration;
import java.util.List;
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

  /** Not pooled, so session state cannot leak into another test. */
  public Mono<Connection> openConnection() {
    return Mono.from(migrationRoleConnections.create());
  }

  // Pooled, because a login for each seed statement would take longer than the statement.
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
   * Runs the request while another transaction holds the statement open. Once the request waits for a lock, takes the
   * step and rolls the other back.
   */
  public <T> Mono<T> answeredOnceTheOtherRolledBack(
      String heldStatement, Mono<Void> stepWhileTheRequestWaits, Callable<T> blockingRequest) {
    return Mono.usingWhen(
        openConnection(),
        other -> answeredBehind(
            other, heldStatement, stepWhileTheRequestWaits, Mono.from(other.rollbackTransaction()), blockingRequest),
        FixtureDatabase::close);
  }

  /** Like {@link #answeredOnceTheOtherRolledBack}, but the other transaction commits. */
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

  /** The lock an update takes: a stronger one would also block a policy's foreign-key check. */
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

  /** A version over the first blob of the file's company, which must exist. */
  public static String versionBy(String author, long fileId, long sizeBytes) {
    return """
        insert into version (company_id, node_id, blob_id, size_bytes, author)
        select file.company_id, file.node_id, stored.blob_id, %d, '%s'
        from node file
        join blob stored on stored.company_id = file.company_id
        where file.node_id = %d
        order by stored.blob_id
        limit 1
        """.formatted(sizeBytes, author, fileId);
  }

  /** Polls pg_locks, the only place where this role sees another session wait. */
  public Mono<Void> aLockWaitedFor() {
    // Without the drop, a poll slower than a tick fails the interval.
    return Flux.interval(Duration.ofMillis(20))
        .onBackpressureDrop()
        .concatMap(_ -> locksWaitedFor())
        .filter(waitedLocks -> waitedLocks > 0)
        .next()
        .timeout(Duration.ofSeconds(10))
        .then();
  }

  /**
   * Waits until the order of transaction numbers can return every record there is. Any transaction in the container
   * holds them back while it writes, also one of PostgreSQL's own.
   */
  public void awaitThatNoOpenTransactionHoldsRecordsBack() {
    Mono<Boolean> everyRecordIsBelowTheOldestOpen = migrationRoleClient.sql("""
            select coalesce(max(tx_number), 0) < pg_snapshot_xmin(pg_current_snapshot())::text::bigint
            from audit.record
            """)
        .map(row -> Boolean.TRUE.equals(row.get(0, Boolean.class)))
        .one();

    Flux.interval(Duration.ofMillis(20))
        .onBackpressureDrop()
        .concatMap(_ -> everyRecordIsBelowTheOldestOpen)
        .filter(Boolean::booleanValue)
        .next()
        .timeout(Duration.ofSeconds(10))
        .block();
  }

  private Mono<Long> locksWaitedFor() {
    return migrationRoleClient.sql("select count(*) from pg_locks where not granted")
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one();
  }

  /**
   * The audit records go last, because truncating an audited table writes one. The storage defaults stay: only a
   * migration writes them.
   */
  public Mono<Void> deleteAllRows() {
    Mono<Void> tablesEmptied = migrationRoleClient.sql("""
            truncate operation, item_tag, tag, rendition, version, blob, company_storage, user_storage,
              acl.access_policy, inactive_user, app_user, node, company restart identity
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

  /** Writes no default policy: only some tests want one. */
  public void insertGlobex() {
    run("insert into company (alias, name) values ('globex', 'Globex')");
  }

  /** Deletes every row first. */
  public long seedAcmeWithFolder(String folderName) {
    seedAcme();
    insertChildren(rootOf(TestCallers.ACME), "kind_rank, name", "(0, '%s')".formatted(folderName));

    return idOf(TestCallers.ACME, folderName);
  }

  /** Only for a folder of the first company. Columns and rows start at {@code kind_rank}. */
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

  /** Only for a file of the first company. */
  public long writeVersion(long fileId, String storageKey, long sizeBytes, String createdAt) {
    run("""
        with stored as (insert into blob (company_id, storage_key) values (1, '%s') returning blob_id)
        insert into version (company_id, node_id, blob_id, size_bytes, author, created_at)
        select 1, %d, blob_id, %d, 'seed', '%s' from stored
        """.formatted(storageKey, fileId, sizeBytes, createdAt));

    return longSelectedBy("select max(version_id) from version", Map.of());
  }

  public void limitCompanyStorage(long companyId, long limitBytes) {
    run("""
        insert into company_storage (company_id, limit_bytes) values (%d, %d)
        on conflict (company_id) do update set limit_bytes = excluded.limit_bytes
        """.formatted(companyId, limitBytes));
  }

  public void limitUserStorage(long companyId, String subject, long limitBytes) {
    run(limitingUserStorage(companyId, subject, limitBytes));
  }

  public static String limitingUserStorage(long companyId, String subject, long limitBytes) {
    return """
        insert into user_storage (company_id, sub, limit_bytes) values (%d, '%s', %d)
        on conflict (company_id, sub) do update set limit_bytes = excluded.limit_bytes
        """.formatted(companyId, subject, limitBytes);
  }

  /** The recorded and the actual bytes of each counter that is wrong. A missing row counts as 0. */
  public List<String> storageCountersThatDifferFromTheVersions() {
    List<String> differingCounters = migrationRoleClient.sql("""
            with counted as (
              select company_id, 'all' as sub, used_bytes from company_storage
              union all
              select company_id, sub, used_bytes from user_storage
            ), stored as (
              select company_id, coalesce(author, 'all') as sub, sum(size_bytes) as bytes from version
              group by grouping sets ((company_id), (company_id, author))
            )
            select format('company %s, %s: %s recorded, %s stored', company_id, sub, coalesce(used_bytes, 0),
                          coalesce(bytes, 0))
            from counted
            full join stored using (company_id, sub)
            where coalesce(used_bytes, 0) <> coalesce(bytes, 0)
            """)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList()
        .block();

    return Objects.requireNonNull(differingCounters);
  }

  /** The trigger outlives the rows: undo it with {@link #allowDeletingVersions()}. */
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

  public long appUserIdOf(String companyAlias, String subject) {
    return longSelectedBy("""
        select app_user.app_user_id from app_user join company using (company_id)
        where company.alias = :alias and app_user.sub = :sub
        """, Map.of("alias", companyAlias, "sub", subject));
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

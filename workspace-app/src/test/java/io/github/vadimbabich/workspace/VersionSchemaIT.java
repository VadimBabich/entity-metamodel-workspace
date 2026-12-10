package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.SqlStates.CHECK_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.FOREIGN_KEY_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.INSUFFICIENT_PRIVILEGE;
import static io.github.vadimbabich.workspace.support.SqlStates.UNIQUE_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.Readable;
import io.r2dbc.spi.Result;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("A file's versions and their blobs")
class VersionSchemaIT {

  private static final long ACME = 1;
  private static final long GLOBEX = 2;
  private static final String NOON = "2026-12-01T12:00:00Z";
  private static final String NEWER = "2026-12-02T10:00:00Z";
  private static final String OLDER = "2026-12-01T10:00:00Z";
  private static final String NEWER_FILE = "4096 sub-carol 2026-12-02 10:00:00+00";

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long acmeFolder;
  private long acmeFile;
  private long globexFile;

  @BeforeEach
  void seedAFolderAndAFileInEachOfTwoCompanies() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, created_by, owner, created_at) values
          (1, %d, 0, 'projects', 0, 'sub-alice', 'sub-alice', '2026-12-01T09:00:00Z'),
          (2, %d, 0, 'plans', 0, 'sub-bob', 'sub-bob', '2026-12-01T09:00:00Z')
        """.formatted(fixtures.rootOf("acme"), fixtures.rootOf("globex")));
    acmeFolder = fixtures.idOf("acme", "projects");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, created_by, owner, created_at)
        values (2, %d, 1, 'plan.txt', 0, 'sub-bob', 'sub-bob', '2026-12-01T09:00:00Z')
        """.formatted(fixtures.idOf("globex", "plans")));
    globexFile = fixtures.idOf("globex", "plan.txt");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, created_by, owner, created_at)
        values (1, %d, 1, 'brief.txt', 0, 'sub-alice', 'sub-alice', '2026-12-01T09:00:00Z')
        """.formatted(acmeFolder));
    acmeFile = fixtures.idOf("acme", "brief.txt");
  }

  @Test
  void aFileKeepsAVersionThatPointsAtItsBlob() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", "2026-12-01T10:00:00Z"));

    StepVerifier.create(textsOf("""
            select blob.storage_key || ' ' || version.size_bytes || ' ' || version.author
            from version join blob using (company_id, blob_id)
            """))
        .assertNext(versions -> assertThat(versions).containsExactly("acme/brief/1 2048 sub-alice"))
        .verifyComplete();
  }

  @Test
  @DisplayName("a version for a folder is refused by the database")
  void aVersionForAFolderIsRefused() {
    Mono<Void> folderVersion = statement(versionOf(ACME, acmeFolder, "acme/projects/1", 0, "sub-alice", NOON));

    StepVerifier.create(folderVersion)
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aVersionMustBeInItsFilesCompany() {
    Mono<Void> crossCompanyVersion = statement(versionOf(ACME, globexFile, "acme/plan/1", 10, "sub-alice", NOON));

    StepVerifier.create(crossCompanyVersion)
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aVersionMustPointAtABlobOfItsOwnCompany() {
    fixtures.run("insert into blob (company_id, storage_key) values (2, 'globex/plan/1')");

    Mono<Void> crossCompanyBlob = statement("""
        insert into version (company_id, node_id, blob_id, size_bytes, author)
        select 1, %d, blob_id, 10, 'sub-alice' from blob where storage_key = 'globex/plan/1'
        """.formatted(acmeFile));

    StepVerifier.create(crossCompanyBlob)
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aStorageKeyIsWrittenOnce() {
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/brief/1')");

    Mono<Void> secondKey = statement("insert into blob (company_id, storage_key) values (1, 'acme/brief/1')");

    StepVerifier.create(secondKey)
        .expectErrorSatisfies(refusedWith(UNIQUE_VIOLATION))
        .verify();
  }

  @Test
  void aVersionsSizeIsNeverNegative() {
    Mono<Void> negativeSize = statement(versionOf(ACME, acmeFile, "acme/brief/1", -1, "sub-alice", NOON));

    StepVerifier.create(negativeSize)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  @DisplayName("the newest version gives its file the size, the modifier and the modification time")
  void theNewestVersionDescribesItsFile() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", "2026-12-01T10:00:00Z"));
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", "2026-12-02T10:00:00Z"));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly("4096 sub-carol 2026-12-02 10:00:00+00"))
        .verifyComplete();
  }

  @Test
  @DisplayName("a version older than the file's newest one, written later, leaves the file as it was")
  void anOlderVersionWrittenLaterLeavesTheFileAsItWas() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", "2026-12-02T10:00:00Z"));
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", "2026-12-01T10:00:00Z"));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly("4096 sub-carol 2026-12-02 10:00:00+00"))
        .verifyComplete();
  }

  @Test
  @DisplayName("a version older than the file's last change gives the file its size but keeps that change")
  void aVersionOlderThanTheLastChangeKeepsIt() {
    fixtures.run("""
        update node set modified_at = '2026-12-03T10:00:00Z', modified_by = 'sub-dave' where name = 'brief.txt'
        """);

    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", NEWER));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly("4096 sub-dave 2026-12-03 10:00:00+00"))
        .verifyComplete();
  }

  @Test
  @DisplayName("a version stamped before its file was created is stored, and the file keeps its creation time")
  void aVersionStampedBeforeItsFileIsStored() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-carol", "2026-11-30T10:00:00Z"));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly("2048 sub-alice 2026-12-01 09:00:00+00"))
        .verifyComplete();
  }

  @Test
  @DisplayName("of two versions created at the same instant, the one written last is the newest")
  void ofTwoVersionsCreatedAtOnceTheLaterIdIsTheNewest() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", "2026-12-02T10:00:00Z"));
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", "2026-12-02T10:00:00Z"));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly("4096 sub-carol 2026-12-02 10:00:00+00"))
        .verifyComplete();
  }

  @Test
  @DisplayName("an older version written while a newer one is still uncommitted leaves the file with the newer one")
  void anOlderVersionRacingANewerOneLeavesTheFileWithTheNewer() {
    Mono<Void> race = Mono.usingWhen(fixtures.openConnection(), this::raceAgainstANewerVersionWrittenBy, this::close);

    StepVerifier.create(race)
        .verifyComplete();
    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly(NEWER_FILE))
        .verifyComplete();
  }

  @Test
  @DisplayName("a temporary node table does not catch what a new version tells its file")
  void aTemporaryNodeTableDoesNotCatchWhatANewVersionTellsItsFile() {
    fixtures.run(shadowedBy("node", versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", NEWER)));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly(NEWER_FILE))
        .verifyComplete();
  }

  @Test
  @DisplayName("a temporary version table does not hide the file's newest version from an older one")
  void aTemporaryVersionTableDoesNotHideTheNewestVersion() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", NEWER));

    fixtures.run(shadowedBy("version", versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", OLDER)));

    StepVerifier.create(fileDescription())
        .assertNext(file -> assertThat(file).containsExactly(NEWER_FILE))
        .verifyComplete();
  }

  @Test
  void theApplicationRoleReadsTheVersionsOfItsCompanyOnly() {
    fixtures.run(versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", NOON));
    fixtures.run(versionOf(GLOBEX, globexFile, "globex/plan/1", 10, "sub-bob", NOON));
    Map<String, String> acmeSetting = Map.of("workspace.company_id", Long.toString(ACME));

    StepVerifier.create(callers.readWithSettings(acmeSetting, "select company_id from version", this::longIn)
            .collectList())
        .assertNext(companies -> assertThat(companies).containsExactly(ACME))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application role reads versions and never writes them: a version is written once")
  void theApplicationRoleCannotWriteAVersion() {
    Map<String, String> acmeSetting = Map.of("workspace.company_id", Long.toString(ACME));

    StepVerifier.create(callers.readWithSettings(acmeSetting, "update version set size_bytes = 0", this::longIn))
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  private static String versionOf(
      long companyId, long fileId, String storageKey, long sizeBytes, String author, String createdAt) {
    return """
        with stored as (insert into public.blob (company_id, storage_key) values (%d, '%s') returning blob_id)
        insert into public.version (company_id, node_id, blob_id, size_bytes, author, created_at)
        select %d, %d, blob_id, %d, '%s', '%s' from stored
        """.formatted(companyId, storageKey, companyId, fileId, sizeBytes, author, createdAt);
  }

  private static String shadowedBy(String table, String statement) {
    return """
        do $$
        begin
          create temporary table %1$s on commit drop as select * from public.%1$s with no data;
          %2$s;
        end
        $$
        """.formatted(table, statement);
  }

  private Mono<Void> raceAgainstANewerVersionWrittenBy(Connection newerWriter) {
    return Mono.usingWhen(
        fixtures.openConnection(), olderWriter -> olderVersionWrittenBeside(newerWriter, olderWriter), this::close);
  }

  private Mono<Void> olderVersionWrittenBeside(Connection newerWriter, Connection olderWriter) {
    Mono<Void> newerWrittenAndHeldOpen = Mono.from(newerWriter.beginTransaction())
        .then(execute(newerWriter, versionOf(ACME, acmeFile, "acme/brief/2", 4096, "sub-carol", NEWER)));
    Mono<Void> olderWritten = Mono.from(olderWriter.beginTransaction())
        .then(execute(olderWriter, versionOf(ACME, acmeFile, "acme/brief/1", 2048, "sub-alice", OLDER)))
        .then(Mono.from(olderWriter.commitTransaction()));
    Mono<Void> newerCommittedOnceTheOlderWaits = aSessionWaitingForALock()
        .then(Mono.from(newerWriter.commitTransaction()));

    return newerWrittenAndHeldOpen.then(Mono.when(olderWritten, newerCommittedOnceTheOlderWaits));
  }

  private Mono<Void> aSessionWaitingForALock() {
    // A poll slower than the interval would leave a tick unrequested, which interval answers with an error.
    return Flux.interval(Duration.ofMillis(20))
        .onBackpressureDrop()
        .concatMap(_ -> sessionsWaitingForALock())
        .filter(waitingSessions -> waitingSessions > 0)
        .next()
        .timeout(Duration.ofSeconds(10))
        .then();
  }

  private Mono<Long> sessionsWaitingForALock() {
    return fixtures.sql("""
            select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'
            """)
        .map(this::longIn)
        .one();
  }

  private static Mono<Void> execute(Connection writer, String statement) {
    return Flux.from(writer.createStatement(statement).execute())
        .concatMap(Result::getRowsUpdated)
        .then();
  }

  private Mono<Void> close(Connection connection) {
    return Mono.from(connection.close());
  }

  private Mono<List<String>> fileDescription() {
    return textsOf("""
        select size_bytes || ' ' || modified_by || ' '
               || to_char(modified_at at time zone 'UTC', 'YYYY-MM-DD HH24:MI:SS') || '+00'
        from node where name = 'brief.txt'
        """);
  }

  private Mono<Void> statement(String sql) {
    return fixtures.sql(sql).then();
  }

  private Mono<List<String>> textsOf(String query) {
    return fixtures.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList();
  }

  private Long longIn(Readable row) {
    return Objects.requireNonNull(row.get(0, Long.class));
  }
}

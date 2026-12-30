package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Readable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("The bytes in the trash, for each company and author")
class TrashedUsageIT {

  private static final Map<String, String> TRANSACTION_OF_ACME = Map.of("workspace.company_id", "1");
  private static final String TRASH_OF_EACH_AUTHOR =
      "select company_id || ' ' || author || ' ' || trashed_bytes from trashed_usage";

  private static final int TRASHED_FILES = 2_000;
  private static final int LIVE_FILES = 4 * TRASHED_FILES;
  private static final int AUTHORS = 100;
  // Twice the 2,021 pages that a page of 100 users read with 20,000 trashed of 100,000 files. A plan that walks the
  // trash once for each user read 141,415 there, 7 for each trashed file; one that looks up each file read 3.
  private static final double MOST_PAGES_READ_PER_TRASHED_FILE = 0.2;
  private static final Pattern PAGES_READ = Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long projects;

  @BeforeEach
  void seedTwoCompanies() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertGlobex();
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/shared'), (2, 'globex/shared')");
  }

  // Truncating a table keeps its statistics, and a later class that compares plans would be planned with these.
  @AfterEach
  void forgetTheStatisticsOfVersions() {
    fixtures.run("""
        select pg_clear_attribute_stats(schemaname::text, tablename::text, attname::text, inherited)
        from pg_stats where schemaname = 'public' and tablename = 'version'
        """);
  }

  @Test
  void aFileTrashedItselfCounts() {
    fixtures.run(versionBy("author", fileIn(projects, "live.txt"), 1));
    long trashedFile = fileIn(projects, "trashed.txt");
    fixtures.run(versionBy("author", trashedFile, 20));

    fixtures.trash(trashedFile);

    assertTrashOfAcme("1 author 20");
  }

  @Test
  @DisplayName("a file counts below a trashed folder at any depth, though it has no mark of its own")
  void aFileBelowATrashedFolderCounts() {
    long inner = folderIn(projects, "Inner");
    long innermost = folderIn(inner, "Innermost");
    fixtures.run(versionBy("author", fileIn(inner, "near.txt"), 1));
    fixtures.run(versionBy("author", fileIn(innermost, "far.txt"), 20));

    fixtures.trash(projects);

    assertTrashOfAcme("1 author 21");
  }

  @Test
  @DisplayName("a file counts once when it, its folder and the folder above were each trashed")
  void aFileTrashedWithItsFoldersCountsOnce() {
    long inner = folderIn(projects, "Inner");
    long file = fileIn(inner, "file.txt");
    fixtures.run(versionBy("author", file, 20));

    fixtures.trash(file);
    fixtures.trash(inner);
    fixtures.trash(projects);

    assertTrashOfAcme("1 author 20");
  }

  @Test
  void aRestoredFileDoesNotCount() {
    long file = fileIn(projects, "file.txt");
    fixtures.run(versionBy("author", file, 20));
    fixtures.trash(file);

    fixtures.run("update node set deleted_at = null where node_id = " + file);

    assertTrashOfAcme();
  }

  @Test
  void eachVersionOfATrashedFileCountsForItsAuthor() {
    long file = fileIn(projects, "file.txt");
    fixtures.run(versionBy("first", file, 20));
    fixtures.run(versionBy("second", file, 300));
    fixtures.run(versionBy("first", file, 4_000));

    fixtures.trash(file);

    assertTrashOfAcme("1 first 4020", "1 second 300");
  }

  @Test
  void theTrashOfAnotherCompanyIsNotShown() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 0, 'Plans', 'seed', 'seed')
        """.formatted(fixtures.rootOf(GLOBEX)));
    long plans = fixtures.idOf(GLOBEX, "Plans");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 1, 'plan.txt', 'seed', 'seed')
        """.formatted(plans));
    fixtures.run(versionBy("author", fixtures.idOf(GLOBEX, "plan.txt"), 20));

    fixtures.trash(plans);

    assertTrashOfAcme();
    assertThat(fixtures.rowsOf("trashed_usage where company_id = 2 and trashed_bytes = 20")).isOne();
  }

  @Test
  @DisplayName("the trash of a page of users is read in one walk, in few pages for each trashed file")
  void theTrashOfAPageOfUsersIsReadInOneWalk() {
    seedALargeTrash();

    Mono<Double> pagesReadPerTrashedFile = callers.readWithSettings(TRANSACTION_OF_ACME, """
            explain (analyze, buffers, costs off, timing off)
            select author, trashed_bytes from trashed_usage
            where company_id = 1 and author in (select 'author-' || n from generate_series(1, %d) n)
            """.formatted(AUTHORS), TrashedUsageIT::textIn)
        .collectList()
        .map(planLines -> (double) pagesReadIn(String.join("\n", planLines)) / TRASHED_FILES);

    expectAnswerThat(pagesReadPerTrashedFile, pages -> assertThat(pages)
        .as("pages read per trashed file")
        .isPositive()
        .isLessThan(MOST_PAGES_READ_PER_TRASHED_FILE));
    assertThat(fixtures.rowsOf("trashed_usage where company_id = 1")).isEqualTo(AUTHORS);
  }

  /** In the shape that was measured: a fifth of the files is in the trash, below folders at three levels. */
  private void seedALargeTrash() {
    long above = folderIn(projects, "trashed");
    long between = folderIn(above, "between");
    long below = folderIn(between, "below");

    filesIn(projects, "live", LIVE_FILES);
    filesIn(above, "above", TRASHED_FILES / 2);
    filesIn(between, "between", TRASHED_FILES / 4);
    filesIn(below, "below", TRASHED_FILES / 4);
    fixtures.trash(above);
    giveEachFileAVersion();

    // Without the vacuum an index-only scan also reads the table, on pages the measured database no longer read.
    fixtures.run("vacuum analyze node");
    fixtures.run("vacuum analyze version");
  }

  private void filesIn(long folderId, String prefix, int count) {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select 1, %d, 1, '%s-' || n, 'seed', 'seed' from generate_series(1, %d) n
        """.formatted(folderId, prefix, count));
  }

  /** Without the triggers: a charge and a new size for each of the versions would take most of the test's time. */
  private void giveEachFileAVersion() {
    fixtures.run("alter table version disable trigger user");

    try {
      fixtures.run("""
          insert into version (company_id, node_id, blob_id, size_bytes, author)
          select 1, file.node_id, 1, 10, 'author-' || 1 + file.node_id %% %d
          from node file
          where file.company_id = 1 and file.kind_rank = 1
          """.formatted(AUTHORS));
    } finally {
      fixtures.run("alter table version enable trigger user");
    }
  }

  private void assertTrashOfAcme(String... trashOfEachAuthor) {
    Mono<List<String>> trashShown = callers
        .readWithSettings(TRANSACTION_OF_ACME, TRASH_OF_EACH_AUTHOR, TrashedUsageIT::textIn)
        .collectList();

    expectAnswerThat(trashShown, shown -> assertThat(shown).containsExactlyInAnyOrder(trashOfEachAuthor));
  }

  private long folderIn(long parentId, String name) {
    fixtures.insertChildren(parentId, "kind_rank, name", "(0, '%s')".formatted(name));

    return fixtures.idOf(ACME, name);
  }

  private long fileIn(long parentId, String name) {
    fixtures.insertChildren(parentId, "kind_rank, name", "(1, '%s')".formatted(name));

    return fixtures.idOf(ACME, name);
  }

  private static String textIn(Readable row) {
    return Objects.requireNonNull(row.get(0, String.class));
  }

  private static long pagesReadIn(String plan) {
    Matcher wholeStatement = PAGES_READ.matcher(plan);
    assertThat(wholeStatement.find()).as(plan).isTrue();

    long foundInMemory = Long.parseLong(wholeStatement.group(1));
    String readFromDisk = Objects.requireNonNullElse(wholeStatement.group(2), "0");

    return foundInMemory + Long.parseLong(readFromDisk);
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.versionsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.FileVersion;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("A file's versions, a page at a time")
class VersionPageIT {


  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long report;
  private long first;
  private long tiedEarlier;
  private long tiedLater;

  @BeforeEach
  void seedAFileWithThreeVersionsAndItsNeighbours() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (0, 'Sub'), (0, 'Closed'), (0, 'Binned'), (1, 'report.pdf'), (1, 'empty.txt'), (1, 'peek.txt')
        """);
    long closed = fixtures.idOf(ACME, "Closed");
    long binned = fixtures.idOf(ACME, "Binned");
    fixtures.insertChildren(closed, "kind_rank, name", "(1, 'hidden.txt')");
    fixtures.insertChildren(binned, "kind_rank, name", "(1, 'binned.txt')");
    fixtures.run("update node set deleted_at = now() where node_id = " + binned);
    fixtures.writePolicy(closed, EVERYONE, 0);
    fixtures.writePolicy(fixtures.idOf(ACME, "peek.txt"), EVERYONE, 1);

    report = fixtures.idOf(ACME, "report.pdf");
    first = fixtures.writeVersion(report, "acme/report/1", 100, "2026-12-01T10:00:00Z");
    tiedEarlier = fixtures.writeVersion(report, "acme/report/2", 200, "2026-12-02T10:00:00Z");
    tiedLater = fixtures.writeVersion(report, "acme/report/3", 300, "2026-12-02T10:00:00Z");
  }

  @Test
  @DisplayName("lists the versions newest first, the id breaking a tie, with the total")
  void listsTheVersionsNewestFirstWithTheTotal() {
    VersionPage versions = pageAt(versionsPath(report), alice());

    assertThat(versions.getItems()).extracting(FileVersion::getId)
        .containsExactly(wireIdOf(tiedLater), wireIdOf(tiedEarlier), wireIdOf(first));
    assertThat(versions.getItems()).extracting(FileVersion::getSizeBytes).containsExactly(300L, 200L, 100L);
    assertThat(versions.getItems().getFirst().getAuthor().getSubject()).isEqualTo("seed");
    assertThat(versions.getTotalCount()).isEqualTo(3L);
    assertThat(versions.getPage()).isZero();
    assertThat(versions.getSize()).isEqualTo(50);
  }

  @Test
  void pagesThroughTheVersions() {
    VersionPage firstPage = pageAt(versionsPath(report) + "?size=2", alice());
    VersionPage secondPage = pageAt(versionsPath(report) + "?size=2&page=1", alice());

    assertThat(firstPage.getItems()).extracting(FileVersion::getId)
        .containsExactly(wireIdOf(tiedLater), wireIdOf(tiedEarlier));
    assertThat(secondPage.getItems()).extracting(FileVersion::getId).containsExactly(wireIdOf(first));
    assertThat(secondPage.getTotalCount()).isEqualTo(3L);
  }

  @Test
  @DisplayName("counts the versions only when the page cannot tell the total")
  void countsOnlyWhenThePageCannotTellTheTotal() {
    try (StatementLog statements = StatementLog.open()) {
      pageAt(versionsPath(report), alice());

      assertThat(countsOn(statements)).isEmpty();
    }

    try (StatementLog statements = StatementLog.open()) {
      pageAt(versionsPath(report) + "?size=1", alice());

      assertThat(countsOn(statements)).hasSize(1);
    }
  }

  @Test
  @DisplayName("the file, its versions and their count are read from one snapshot")
  void theFileItsVersionsAndTheirCountAreReadFromOneSnapshot() {
    try (StatementLog statements = StatementLog.open()) {
      pageAt(versionsPath(report) + "?size=1", alice());

      String begin = statements.statements().stream()
          .filter(statement -> statement.startsWith("BEGIN"))
          .findFirst()
          .orElseThrow();
      List<String> insideTheTransaction = statements.onlyTransactionBegunBy(begin);

      assertThat(begin).contains("REPEATABLE READ");
      assertThat(statements.statementsOn("version")).hasSize(2).isSubsetOf(insideTheTransaction);
      assertThat(statements.statementsOn("node_permission")).isNotEmpty().isSubsetOf(insideTheTransaction);
    }
  }

  @Test
  void aFileWithoutAVersionHasAnEmptyPage() {
    VersionPage versions = pageAt(versionsPath(fixtures.idOf(ACME, "empty.txt")), alice());

    assertThat(versions.getItems()).isEmpty();
    assertThat(versions.getTotalCount()).isZero();
  }

  @Test
  @DisplayName("a folder, a hidden file, a file below a trashed folder and an absent id are not found")
  void whatIsNoFileTheCallerMaySeeIsNotFound() {
    List<String> notFiles = List.of(
        versionsPath(fixtures.idOf(ACME, "Sub")),
        versionsPath(fixtures.idOf(ACME, "hidden.txt")),
        versionsPath(fixtures.idOf(ACME, "binned.txt")),
        versionsPath(999999));

    for (String path : notFiles) {
      expectProblem(client, path, alice(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }
  }

  @Test
  @DisplayName("a file the caller may see but not read is refused")
  void aFileTheCallerMayOnlySeeIsRefused() {
    String peekedFile = versionsPath(fixtures.idOf(ACME, "peek.txt"));

    expectProblem(client, peekedFile, alice(), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  void requiresTheReadRole() {
    JwtMutator listOnlyAlice = holdingOnly(alice(), "list");

    expectProblem(client, versionsPath(report), listOnlyAlice, HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  void requiresAToken() {
    client.get().uri(versionsPath(report)).exchange()
        .expectStatus().isUnauthorized();
  }

  private static List<String> countsOn(StatementLog statements) {
    return statements.selectsOn("version").stream()
        .filter(select -> select.toLowerCase(Locale.ROOT).contains("count("))
        .toList();
  }

  private VersionPage pageAt(String path, JwtMutator caller) {
    return ListingRequests.bodyAt(client, path, caller, VersionPage.class);
  }
}

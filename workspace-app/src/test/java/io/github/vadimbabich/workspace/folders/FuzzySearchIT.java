package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CURSOR_OF_ANOTHER_QUERY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Fuzzy search by name, closest match first")
class FuzzySearchIT {

  private static final String TEST_THRESHOLD = "0.4";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  ConnectionFactory applicationConnections;

  private long projects;
  private String projectsChildren;

  @BeforeEach
  void seedNamesNearAndFarFromTheSearch() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, created_by, owner) values
          (1, %1$d, 0, 'quarterly', 0, 'seed', 'seed'),
          (1, %1$d, 0, 'archive', 0, 'seed', 'seed'),
          (1, %1$d, 1, 'quarterly-report.pdf', 300, 'seed', 'seed'),
          (1, %1$d, 1, 'quarterly-plan.txt', 100, 'seed', 'seed'),
          (1, %1$d, 1, 'report.pdf', 200, 'seed', 'seed'),
          (1, %1$d, 1, 'reports-2026.pdf', 400, 'seed', 'seed'),
          (1, %1$d, 1, 'annual-reports.pdf', 350, 'seed', 'seed'),
          (1, %1$d, 1, 'holiday.jpg', 500, 'seed', 'seed')
        """.formatted(projects));
    projectsChildren = childrenPath(projects);
  }

  @Test
  @DisplayName("every pooled connection of the application runs with the configured threshold")
  void everyPooledConnectionRunsWithTheConfiguredThreshold() {
    Flux<String> thresholdsOfConcurrentConnections = Flux.range(0, 4)
        .flatMap(_ -> Mono.usingWhen(
            applicationConnections.create(), FuzzySearchIT::thresholdOf, Connection::close), 4);

    StepVerifier.create(thresholdsOfConcurrentConnections.collectList())
        .assertNext(thresholds -> assertThat(thresholds).hasSize(4).containsOnly(TEST_THRESHOLD))
        .verifyComplete();
  }

  @Test
  @DisplayName("a misspelt search finds the name it means")
  void aMisspeltSearchFindsTheNameItMeans() {
    NodePage matches = pageAt(client, projectsChildren + "?q=quartrly reprot", alice());

    assertThat(namesOf(matches)).contains("quarterly-report.pdf").doesNotContain("holiday.jpg", "archive");
  }

  @Test
  @DisplayName("a search alone lists folders first, then the closest match first, ties by name")
  void aSearchAloneListsFoldersFirstThenTheClosestMatchFirst() {
    NodePage matches = pageAt(client, projectsChildren + "?q=report", alice());

    assertThat(namesOf(matches)).containsExactlyElementsOf(reportMatchesClosestFirst());
    assertThat(namesOf(matches)).startsWith("quarterly-report.pdf", "report.pdf");
    assertThat(namesOf(matches).indexOf("annual-reports.pdf"))
        .as("a farther match comes after a closer one though its name sorts first")
        .isGreaterThan(namesOf(matches).indexOf("report.pdf"));
  }

  @Test
  @DisplayName("a search matches folders by their names too")
  void aSearchMatchesFoldersByTheirNamesToo() {
    NodePage matches = pageAt(client, projectsChildren + "?q=quarterly", alice());

    assertThat(namesOf(matches).getFirst()).isEqualTo("quarterly");
  }

  @Test
  @DisplayName("one character finds every name with a word that starts with it, in any case")
  void oneCharacterFindsEveryNameWithAWordThatStartsWithIt() {
    seedNamesForShortSearches();

    NodePage matches = pageAt(client, projectsChildren + "?q=q", alice());

    assertThat(namesOf(matches))
        .containsExactlyInAnyOrder("quarterly", "quarterly-report.pdf", "quarterly-plan.txt", "notes-Q3.txt");
  }

  @Test
  @DisplayName("two characters find only the names with a word that starts with both")
  void twoCharactersFindOnlyTheNamesWithAWordThatStartsWithBoth() {
    seedNamesForShortSearches();

    NodePage matches = pageAt(client, projectsChildren + "?q=qu", alice());

    assertThat(namesOf(matches)).containsExactlyInAnyOrder("quarterly", "quarterly-report.pdf", "quarterly-plan.txt");
  }

  @Test
  @DisplayName("a short search matches the start of a word, never the inside of one")
  void aShortSearchMatchesTheStartOfAWordNeverTheInsideOfOne() {
    seedNamesForShortSearches();

    NodePage matches = pageAt(client, projectsChildren + "?q=re", alice());

    assertThat(namesOf(matches))
        .containsExactlyInAnyOrder("quarterly-report.pdf", "report.pdf", "reports-2026.pdf", "annual-reports.pdf");
  }

  @Test
  @DisplayName("with an explicit sort the search only filters, and the sort orders the matches")
  void withAnExplicitSortTheSearchOnlyFilters() {
    NodePage matchesBySize = pageAt(client, projectsChildren + "?q=report&sort=-size", alice());

    assertThat(namesOf(matchesBySize)).containsExactlyElementsOf(reportMatchesLargestFirst());
  }

  @Test
  @DisplayName("a search, a size range, a media kind and paging combine in one query, closest match first")
  void aSearchASizeRangeAMediaKindAndPagingCombineInOneQuery() {
    List<String> closestFirst = namesOf(pageAt(client, projectsChildren + "?q=report", alice()));
    List<String> inTheSizeRange = namesOf(pageAt(client, projectsChildren + "?sizeGte=250&sizeLte=400", alice()));
    List<String> ofTheKind = namesOf(pageAt(client, projectsChildren + "?mediaKind=OTHER", alice()));
    List<String> matchingAllThree = new ArrayList<>(closestFirst);
    matchingAllThree.retainAll(inTheSizeRange);
    matchingAllThree.retainAll(ofTheKind);

    List<String> combined = namesWalking(
        client, projectsChildren + "?q=report&sizeGte=250&sizeLte=400&mediaKind=OTHER&limit=1", alice());

    assertThat(matchingAllThree).hasSizeGreaterThan(1).hasSizeLessThan(closestFirst.size());
    assertThat(combined).containsExactlyElementsOf(matchingAllThree);
  }

  @Test
  @DisplayName("walking the closest-first matches page by page returns each once, in order")
  void walkingTheClosestFirstMatchesReturnsEachOnceInOrder() {
    List<String> walkedMatches = namesWalking(client, projectsChildren + "?q=report&limit=1", alice());

    assertThat(walkedMatches).containsExactlyElementsOf(reportMatchesClosestFirst());
  }

  @Test
  @DisplayName("a search text without a letter or digit lists nothing, even beside a name that holds it")
  void aSearchTextWithoutALetterOrDigitListsNothing() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 1, 'draft--v2_final.txt', 'seed', 'seed')
        """.formatted(projects));

    for (String searchText : List.of("--", "_")) {
      NodePage matches = pageAt(client, projectsChildren + "?q=" + searchText, alice());

      assertThat(matches.getItems()).as("q=%s", searchText).isEmpty();
    }
  }

  @Test
  @DisplayName("a search text holding a NUL character answers invalid-request: the database stores none in text")
  void aSearchTextHoldingANulCharacterAnswersInvalidRequest() {
    for (String searchText : List.of("%00", "report%00")) {
      client.mutateWith(alice()).get().uri(URI.create(projectsChildren + "?q=" + searchText)).exchange()
          .expectStatus().isEqualTo(HttpStatus.BAD_REQUEST)
          .expectBody().jsonPath("$.type").isEqualTo(INVALID_REQUEST);
    }
  }

  @Test
  @DisplayName("a cursor issued for one search belongs to another query under another")
  void aCursorIssuedForOneSearchBelongsToAnotherQueryUnderAnother() {
    String reportCursor = pageAt(client, projectsChildren + "?q=report&limit=1", alice()).getNextCursor();

    expectRefusal(client, projectsChildren + "?q=quarterly&limit=1&cursor=" + reportCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  @DisplayName("an empty or overlong search text answers invalid-request")
  void anEmptyOrOverlongSearchTextAnswersInvalidRequest() {
    for (String searchText : List.of("", "x".repeat(256))) {
      expectRefusal(client, projectsChildren + "?q=" + searchText, alice(), INVALID_REQUEST);
    }
  }

  // Each holds a search text inside a word, or at the start of a later word in upper case.
  private void seedNamesForShortSearches() {
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'notes-Q3.txt'), (1, 'faq.txt'), (1, 'unread.txt')");
  }

  private List<String> reportMatchesClosestFirst() {
    return fixtures.sql("""
            select name from node
            where parent_id = :parent and word_similarity(:search, name) >= %s
            order by kind_rank, :search <<-> name, name, node_id
            """.formatted(TEST_THRESHOLD))
        .bind("parent", projects)
        .bind("search", "report")
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList()
        .blockOptional()
        .orElseThrow();
  }

  private List<String> reportMatchesLargestFirst() {
    List<String> matches = reportMatchesClosestFirst();

    return fixtures.sql("""
            select name from node where parent_id = :parent and name = any(:names)
            order by kind_rank, size_bytes desc, name, node_id
            """)
        .bind("parent", projects)
        .bind("names", matches.toArray(new String[0]))
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList()
        .blockOptional()
        .orElseThrow();
  }

  private static Mono<String> thresholdOf(Connection connection) {
    return Mono.from(connection.createStatement("select current_setting('pg_trgm.word_similarity_threshold')").execute())
        .flatMap(execution -> Mono.from(execution.map(row -> Objects.requireNonNull(row.get(0, String.class)))));
  }
}

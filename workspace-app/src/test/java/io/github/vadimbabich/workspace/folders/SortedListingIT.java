package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CURSOR_OF_ANOTHER_QUERY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.UNSUPPORTED_SORT;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.vadimbabich.workspace.contract.model.MediaKind;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Listing order chosen by the sort parameter")
class SortedListingIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  MeterRegistry meters;

  private String projectsChildren;

  @BeforeEach
  void seedFoldersAndFilesOfDifferentSizesAndTimes() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(fixtures.rootOf(ACME), "kind_rank, name", "(0, 'Zeta')");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, media_kind, created_by, owner,
                          modified_at) values
          (1, %1$d, 0, 'beta', 0, 0, 'seed', 'seed', now() + interval '1 minute'),
          (1, %1$d, 0, 'alpha', 0, 0, 'seed', 'seed', now() + interval '2 minutes'),
          (1, %1$d, 1, 'a.txt', 30, 5, 'seed', 'seed', now() + interval '4 minutes'),
          (1, %1$d, 1, 'b.txt', 10, 3, 'seed', 'seed', now() + interval '1 minute'),
          (1, %1$d, 1, 'c.txt', 30, 2, 'seed', 'seed', now() + interval '3 minutes'),
          (1, %1$d, 1, 'd.txt', 20, 3, 'seed', 'seed', now() + interval '3 minutes')
        """.formatted(projects));
    projectsChildren = childrenPath(projects);
  }

  static Stream<Arguments> everyOfferedOrder() {
    return Stream.of(
        Arguments.of("name", List.of("alpha", "beta", "a.txt", "b.txt", "c.txt", "d.txt")),
        Arguments.of("-name", List.of("beta", "alpha", "d.txt", "c.txt", "b.txt", "a.txt")),
        Arguments.of("size", List.of("alpha", "beta", "b.txt", "d.txt", "a.txt", "c.txt")),
        Arguments.of("-size", List.of("alpha", "beta", "a.txt", "c.txt", "d.txt", "b.txt")),
        Arguments.of("size,name", List.of("alpha", "beta", "b.txt", "d.txt", "a.txt", "c.txt")),
        Arguments.of("size,-name", List.of("beta", "alpha", "b.txt", "d.txt", "c.txt", "a.txt")),
        Arguments.of("-size,-name", List.of("beta", "alpha", "c.txt", "a.txt", "d.txt", "b.txt")),
        Arguments.of("modified", List.of("beta", "alpha", "b.txt", "c.txt", "d.txt", "a.txt")),
        Arguments.of("-modified", List.of("alpha", "beta", "a.txt", "c.txt", "d.txt", "b.txt")),
        Arguments.of("-modified,name", List.of("alpha", "beta", "a.txt", "c.txt", "d.txt", "b.txt")),
        Arguments.of("modified,-name", List.of("beta", "alpha", "b.txt", "d.txt", "c.txt", "a.txt")),
        Arguments.of("-modified,-name", List.of("alpha", "beta", "a.txt", "d.txt", "c.txt", "b.txt")),
        Arguments.of("type", List.of("alpha", "beta", "c.txt", "b.txt", "d.txt", "a.txt")),
        Arguments.of("-type", List.of("alpha", "beta", "a.txt", "b.txt", "d.txt", "c.txt")),
        Arguments.of("type,-name", List.of("beta", "alpha", "c.txt", "d.txt", "b.txt", "a.txt")),
        Arguments.of("-type,-name", List.of("beta", "alpha", "a.txt", "d.txt", "b.txt", "c.txt")));
  }

  @ParameterizedTest(name = "sort={0}")
  @MethodSource("everyOfferedOrder")
  @DisplayName("each offered order lists folders first, in its order, on one page and page by page")
  void eachOfferedOrderListsInItsOrderOnOnePageAndPageByPage(String sort, List<String> expectedNames) {
    NodePage wholeFolder = pageAt(client, projectsChildren + "?sort=" + sort, alice());

    assertThat(namesOf(wholeFolder)).containsExactlyElementsOf(expectedNames);
    assertThat(namesWalkingByTwo(sort)).containsExactlyElementsOf(expectedNames);
  }

  @Test
  @DisplayName("each listing page counts its order, so the use of every order and its index can be read")
  void eachListingPageCountsItsOrder() {
    double sizeListingsBefore = sizeListingsCounted();

    pageAt(client, projectsChildren + "?sort=size", alice());
    pageAt(client, projectsChildren + "?sort=size,name", alice());

    assertThat(sizeListingsCounted()).isEqualTo(sizeListingsBefore + 2);
  }

  @Test
  @DisplayName("the top level takes the same sort")
  void theTopLevelTakesTheSameSort() {
    NodePage topLevelByNameDescending = pageAt(client, TOP_LEVEL + "?sort=-name", alice());

    assertThat(namesOf(topLevelByNameDescending)).containsExactly("Zeta", "Projects");
  }

  @Test
  @DisplayName("a file carries its size and media kind; a folder carries neither")
  void aFileCarriesItsSizeAndMediaKindAndAFolderNeither() {
    NodePage wholeFolder = pageAt(client, projectsChildren, alice());

    assertThat(wholeFolder.getItems()).extracting(Node::getName, Node::getSizeBytes, Node::getMediaKind).contains(
        tuple("alpha", null, null),
        tuple("a.txt", 30L, MediaKind.TEXT),
        tuple("b.txt", 10L, MediaKind.IMAGE),
        tuple("c.txt", 30L, MediaKind.DOCUMENT));
  }

  @Test
  @DisplayName("two keys bind alike as one comma-separated value and as the parameter repeated")
  void twoKeysBindAlikeCommaSeparatedAndRepeated() {
    NodePage commaSeparated = pageAt(client, projectsChildren + "?sort=-size,-name", alice());
    NodePage repeated = pageAt(client, projectsChildren + "?sort=-size&sort=-name", alice());

    assertThat(namesOf(repeated)).containsExactlyElementsOf(namesOf(commaSeparated));
  }

  @ParameterizedTest(name = "sort={0}")
  @DisplayName("a key or a pair not offered answers unsupported-sort, naming the offered keys")
  @MethodSource("sortsNotOffered")
  void aKeyOrPairNotOfferedAnswersUnsupportedSort(String sort) {
    client.mutateWith(alice()).get().uri(projectsChildren + "?sort=" + sort).exchange()
        .expectStatus().isEqualTo(HttpStatus.BAD_REQUEST)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(UNSUPPORTED_SORT)
        .jsonPath("$.detail").value(String.class, detail -> assertThat(detail)
            .contains("name", "-name", "size", "-size", "modified", "-modified", "type", "-type"));
  }

  static Stream<String> sortsNotOffered() {
    return Stream.of("bogus", "created", "name,size", "size,modified", "-name,name", "size,size",
        ",", "size&sort=");
  }

  @Test
  @DisplayName("three keys answer invalid-request")
  void threeKeysAnswerInvalidRequest() {
    expectRefusal(client, projectsChildren + "?sort=size,name,-name", alice(), INVALID_REQUEST);
  }

  @Test
  @DisplayName("a cursor issued for one order belongs to another query under another order")
  void aCursorIssuedForOneOrderBelongsToAnotherQueryUnderAnother() {
    String sizeCursor = pageAt(client, projectsChildren + "?sort=size&limit=2", alice()).getNextCursor();

    expectRefusal(client, projectsChildren + "?sort=-size&limit=2&cursor=" + sizeCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
  }

  private double sizeListingsCounted() {
    Counter listings = meters.find("workspace.listings").tag("order", "size_ascending").counter();

    if (listings == null) {
      return 0;
    }

    return listings.count();
  }

  private List<String> namesWalkingByTwo(String sort) {
    return namesWalking(client, projectsChildren + "?sort=" + sort + "&limit=2", alice());
  }
}

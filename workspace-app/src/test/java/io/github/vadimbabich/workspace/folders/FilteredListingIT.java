package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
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
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.net.URI;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Listings filtered by size, creation time, media kind and content type")
class FilteredListingIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private String projectsChildren;

  @BeforeEach
  void seedFilesOfDifferentSizesTimesAndTypes() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, media_kind, content_type, created_by,
                          owner, created_at, modified_at) values
          (1, %1$d, 0, 'drafts', 0, 0, null, 'seed', 'seed', timestamptz '2026-03-01T00:00:00Z',
           timestamptz '2026-03-01T00:00:00Z'),
          (1, %1$d, 1, 'notes.txt', 10, 5, 'text/plain', 'seed', 'seed', timestamptz '2026-01-01T00:00:00Z',
           timestamptz '2026-06-01T00:00:00Z'),
          (1, %1$d, 1, 'photo.png', 2000, 3, 'image/png', 'seed', 'seed', timestamptz '2026-02-01T00:00:00Z',
           timestamptz '2026-02-01T00:00:00Z'),
          (1, %1$d, 1, 'scan.jpg', 3000, 3, 'image/jpeg', 'seed', 'seed', timestamptz '2026-03-01T00:00:00Z',
           timestamptz '2026-03-01T00:00:00Z'),
          (1, %1$d, 1, 'report.pdf', 500, 2, 'application/pdf', 'seed', 'seed', timestamptz '2026-04-01T00:00:00Z',
           timestamptz '2026-04-01T00:00:00Z'),
          (1, %1$d, 1, 'odd.bin', 70, 4, 'text/x_odd', 'seed', 'seed', timestamptz '2026-05-01T00:00:00Z',
           timestamptz '2026-05-01T00:00:00Z')
        """.formatted(projects));
    projectsChildren = childrenPath(projects);
  }

  static Stream<Arguments> eachFilterAlone() {
    return Stream.of(
        Arguments.of("sizeGte=500", List.of("photo.png", "report.pdf", "scan.jpg")),
        Arguments.of("sizeLte=70", List.of("notes.txt", "odd.bin")),
        Arguments.of("sizeGte=0", List.of("notes.txt", "odd.bin", "photo.png", "report.pdf", "scan.jpg")),
        Arguments.of("modifiedFrom=2026-05-01T00:00:00Z", List.of("notes.txt", "odd.bin")),
        Arguments.of("modifiedBefore=2026-03-01T00:00:00Z", List.of("photo.png")),
        Arguments.of("createdFrom=2026-03-01T00:00:00Z", List.of("drafts", "odd.bin", "report.pdf", "scan.jpg")),
        Arguments.of("createdBefore=2026-03-01T00:00:00Z", List.of("notes.txt", "photo.png")),
        Arguments.of("mediaKind=IMAGE", List.of("photo.png", "scan.jpg")),
        Arguments.of("mediaKind=IMAGE&mediaKind=DOCUMENT", List.of("photo.png", "report.pdf", "scan.jpg")),
        Arguments.of("contentType=image/png&contentType=application/pdf", List.of("photo.png", "report.pdf")),
        Arguments.of("contentTypePrefix=image/", List.of("photo.png", "scan.jpg")),
        Arguments.of("contentType=IMAGE/PNG", List.of("photo.png")),
        Arguments.of("contentTypePrefix=Image/", List.of("photo.png", "scan.jpg")),
        Arguments.of("contentTypePrefix=image/&contentTypePrefix=text/",
            List.of("notes.txt", "odd.bin", "photo.png", "scan.jpg")),
        Arguments.of("contentTypePrefix=image/,application/", List.of("photo.png", "report.pdf", "scan.jpg")),
        Arguments.of("contentType=image/png&contentTypePrefix=image/", List.of("photo.png")),
        Arguments.of("contentType=application/pdf&contentTypePrefix=image/", List.of()),
        Arguments.of("sizeGte=600&sizeLte=10", List.of()),
        Arguments.of("createdFrom=2026-05-01T00:00:00Z&createdBefore=2026-01-01T00:00:00Z", List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("eachFilterAlone")
  @DisplayName("each filter alone changes the answer to exactly the items it names")
  void eachFilterAloneListsExactlyTheItemsItNames(String filter, List<String> expectedNames) {
    NodePage filteredPage = pageAt(client, projectsChildren + "?" + filter, alice());

    assertThat(namesOf(filteredPage)).containsExactlyElementsOf(expectedNames);
  }

  @Test
  @DisplayName("a creation time given with another offset is the same instant")
  void aCreationTimeWithAnotherOffsetIsTheSameInstant() {
    URI encodedOffset = URI.create(projectsChildren + "?createdFrom=2026-03-01T01:00:00%2B01:00");

    NodePage filteredPage = client.mutateWith(alice()).get().uri(encodedOffset).exchange()
        .expectStatus().isOk()
        .expectBody(NodePage.class)
        .returnResult().getResponseBody();

    assertThat(filteredPage).isNotNull();
    assertThat(namesOf(filteredPage)).containsExactly("drafts", "odd.bin", "report.pdf", "scan.jpg");
  }

  static Stream<Arguments> timesAtTheEdgesOfWhatTheDatabaseHolds() {
    List<String> everyItem = List.of("drafts", "notes.txt", "odd.bin", "photo.png", "report.pdf", "scan.jpg");

    return Stream.of(
        Arguments.of("createdFrom=%2B294276-12-31T23:59:59.999999Z", List.of()),
        Arguments.of("modifiedBefore=%2B294276-12-31T23:59:59.999999Z", everyItem),
        Arguments.of("createdFrom=-5000-01-01T00:00:00Z", everyItem),
        Arguments.of("modifiedBefore=-5000-01-01T00:00:00Z", List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("timesAtTheEdgesOfWhatTheDatabaseHolds")
  @DisplayName("the latest time the database holds, and a time before its earliest, still filter")
  void aTimeAtTheEdgesOfWhatTheDatabaseHoldsStillFilters(String encodedFilter, List<String> expectedNames) {
    URI encodedQuery = URI.create(projectsChildren + "?" + encodedFilter);

    NodePage filteredPage = client.mutateWith(alice()).get().uri(encodedQuery).exchange()
        .expectStatus().isOk()
        .expectBody(NodePage.class)
        .returnResult().getResponseBody();

    assertThat(filteredPage).isNotNull();
    assertThat(namesOf(filteredPage)).containsExactlyElementsOf(expectedNames);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {
      "createdFrom=%2B300000-01-01T00:00:00Z", "createdBefore=%2B294277-01-01T00:00:00Z",
      "modifiedFrom=%2B294276-12-31T23:59:59.9999999Z", "modifiedBefore=%2B294276-12-31T23:59:59-01:00"})
  @DisplayName("a time later than the database holds answers invalid-request")
  void aTimeLaterThanTheDatabaseHoldsAnswersInvalidRequest(String encodedFilter) {
    URI encodedQuery = URI.create(projectsChildren + "?" + encodedFilter);

    WebTestClient.ResponseSpec response = client.mutateWith(alice()).get().uri(encodedQuery).exchange();

    expectProblem(response, HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  @DisplayName("filters combine with each other, with a sort and with paging in one query")
  void filtersCombineWithEachOtherWithASortAndWithPaging() {
    String imagesAndDocumentsBySize = projectsChildren
        + "?mediaKind=IMAGE&mediaKind=DOCUMENT&sizeGte=500&sizeLte=3000&sort=-size&limit=2";

    assertThat(namesWalking(client, imagesAndDocumentsBySize, alice())).containsExactly("scan.jpg", "photo.png", "report.pdf");
  }

  @Test
  @DisplayName("prefixes given together match any of them, and never widen past the other filters or the caller's view")
  void prefixesMatchAnyOfThemWithinEveryOtherCondition() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, media_kind, content_type, created_by,
                          owner) values
          (1, %1$d, 1, 'big-elsewhere.txt', 5000, 5, 'text/plain', 'seed', 'seed'),
          (1, %2$d, 1, 'big-hidden.txt', 4000, 5, 'text/plain', 'seed', 'seed')
        """.formatted(fixtures.idOf("acme", "drafts"), fixtures.idOf("acme", "Projects")));
    fixtures.writePolicy(fixtures.idOf("acme", "big-hidden.txt"), "{}", 0);

    NodePage largeImagesOrTexts =
        pageAt(client, projectsChildren + "?contentTypePrefix=image/&contentTypePrefix=text/&sizeGte=1000", alice());

    assertThat(namesOf(largeImagesOrTexts)).containsExactly("photo.png", "scan.jpg");
  }

  @Test
  @DisplayName("a content-type prefix matches its underscore literally, not as a wildcard")
  void aContentTypePrefixMatchesItsUnderscoreLiterally() {
    NodePage literalUnderscore = pageAt(client, projectsChildren + "?contentTypePrefix=text/x_", alice());
    NodePage wildcardWouldMatch = pageAt(client, projectsChildren + "?contentTypePrefix=image/p_g", alice());

    assertThat(namesOf(literalUnderscore)).containsExactly("odd.bin");
    assertThat(namesOf(wildcardWouldMatch)).isEmpty();
  }

  @Test
  @DisplayName("a cursor whose item stopped matching the filter between pages still resumes after it")
  void aCursorWhoseItemStoppedMatchingTheFilterStillResumes() {
    NodePage firstPage = pageAt(client, projectsChildren + "?sizeGte=500&limit=2", alice());
    assertThat(namesOf(firstPage)).containsExactly("photo.png", "report.pdf");
    fixtures.run("update node set size_bytes = 1 where name = 'report.pdf'");

    NodePage secondPage = pageAt(
        client, projectsChildren + "?sizeGte=500&limit=2&cursor=" + firstPage.getNextCursor(), alice());

    assertThat(namesOf(secondPage)).containsExactly("scan.jpg");
  }

  @Test
  @DisplayName("a cursor issued under one filter belongs to another query under another")
  void aCursorIssuedUnderOneFilterBelongsToAnotherQueryUnderAnother() {
    String filteredCursor = pageAt(client, projectsChildren + "?sizeGte=10&limit=2", alice()).getNextCursor();

    expectRefusal(client, projectsChildren + "?sizeGte=20&limit=2&cursor=" + filteredCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
  }

  static Stream<String> filtersOutsideTheirBounds() {
    return Stream.of("sizeGte=-1", "mediaKind=BOGUS", "createdFrom=2026-03-01T00:00:00",
        "contentTypePrefix=" + "x".repeat(256), "contentType=image", "contentType=image/p%20ng",
        "contentType=%C3%BCnicode/type", "contentTypePrefix=/png", "contentTypePrefix=image;",
        "mediaKind=IMAGE,", "mediaKind=,", "mediaKind=IMAGE&mediaKind=",
        "contentTypePrefix=" + "a/,".repeat(20) + "a/", "contentTypePrefix=image/&contentTypePrefix=");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("filtersOutsideTheirBounds")
  @DisplayName("a filter outside its documented bounds answers invalid-request")
  void aFilterOutsideItsBoundsAnswersInvalidRequest(String filter) {
    expectRefusal(client, projectsChildren + "?" + filter, alice(), INVALID_REQUEST);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("queriesWithAParameterNoOperationDeclares")
  @DisplayName("a query parameter the operation does not declare answers invalid-request naming the first such parameter")
  void aParameterTheOperationDoesNotDeclareAnswersInvalidRequest(String query, String refusedName) {
    for (String listing : List.of(projectsChildren, ListingRequests.TOP_LEVEL)) {
      client.mutateWith(alice()).get().uri(listing + "?" + query).exchange()
          .expectStatus().isEqualTo(HttpStatus.BAD_REQUEST)
          .expectBody()
          .jsonPath("$.type").isEqualTo(INVALID_REQUEST)
          .jsonPath("$.errors.length()").isEqualTo(1)
          .jsonPath("$.errors[0].parameter").isEqualTo(refusedName)
          .jsonPath("$.errors[0].detail").isNotEmpty()
          .jsonPath("$.parameter").doesNotExist();
    }
  }

  static Stream<Arguments> queriesWithAParameterNoOperationDeclares() {
    return Stream.of(
        Arguments.of("sizeGt=5", "sizeGt"),
        Arguments.of("sizeGte=5&Sort=name", "Sort"),
        Arguments.of("offset=10&sizeGt=5", "offset"));
  }

  @Test
  @DisplayName("a declared parameter outside its range answers invalid-request without naming a parameter")
  void aDeclaredParameterOutsideItsRangeNamesNoParameter() {
    client.mutateWith(alice()).get().uri(projectsChildren + "?limit=0").exchange()
        .expectStatus().isEqualTo(HttpStatus.BAD_REQUEST)
        .expectBody()
        .jsonPath("$.type").isEqualTo(INVALID_REQUEST)
        .jsonPath("$.errors").doesNotExist();
  }

  @Test
  @DisplayName("an unknown parameter without a token is still answered 401 first")
  void anUnknownParameterWithoutATokenIsStillUnauthenticated() {
    client.get().uri(projectsChildren + "?sizeGt=5").exchange()
        .expectStatus().isEqualTo(HttpStatus.UNAUTHORIZED);
  }
}

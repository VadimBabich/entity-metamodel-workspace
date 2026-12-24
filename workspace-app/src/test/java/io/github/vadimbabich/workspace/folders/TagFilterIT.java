package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_LIST;
import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.descendantsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CURSOR_OF_ANOTHER_QUERY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_NAME;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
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
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Listings filtered by tags")
class TagFilterIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long papers;
  private String papersChildren;

  @BeforeEach
  void seedTaggedItems() {
    papers = fixtures.seedAcmeWithFolder("Papers");
    fixtures.insertChildren(papers, "kind_rank, name",
        "(0, 'Archive'), (1, 'a.txt'), (1, 'b.txt'), (1, 'c.txt'), (1, 'd.txt')");
    fixtures.run("insert into tag (company_id, name, created_by) values (1, 'Urgent', 'seed'), (1, 'Paid', 'seed')");

    tagged("Archive", "Urgent");
    tagged("a.txt", "Urgent");
    tagged("a.txt", "Paid");
    tagged("b.txt", "Paid");
    tagged("d.txt", "Urgent");
    papersChildren = childrenPath(papers);
  }

  static Stream<Arguments> filtersByTags() {
    return Stream.of(
        Arguments.of("tag=Urgent", List.of("Archive", "a.txt", "d.txt")),
        Arguments.of("tag=urgent", List.of("Archive", "a.txt", "d.txt")),
        Arguments.of("tag= Urgent ", List.of("Archive", "a.txt", "d.txt")),
        Arguments.of("tag=Urgent&tag=Paid", List.of("a.txt")),
        Arguments.of("tag=Urgent&tag=URGENT", List.of("Archive", "a.txt", "d.txt")),
        Arguments.of("tag=Unknown", List.of()),
        Arguments.of("tag=Urgent&tag=Unknown", List.of()),
        Arguments.of("tagAny=Urgent&tagAny=Paid", List.of("Archive", "a.txt", "b.txt", "d.txt")),
        Arguments.of("tagAny=Paid", List.of("a.txt", "b.txt")),
        Arguments.of("tagAny=Paid&tagAny=Unknown", List.of("a.txt", "b.txt")),
        Arguments.of("tagAny=Unknown", List.of()),
        Arguments.of("tag=Paid&tagAny=Urgent", List.of("a.txt")),
        Arguments.of("untagged=true", List.of("c.txt")),
        Arguments.of("tag=Urgent&mediaKind=OTHER", List.of("a.txt", "d.txt")),
        Arguments.of("tag=Paid,Urgent", List.of()),
        Arguments.of("tagAny=Urgent&tagAny=Paid&sizeLte=10", List.of("a.txt", "b.txt", "d.txt")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("filtersByTags")
  @DisplayName("a filter lists exactly the items that carry all, any or none of the tags, with the other filters")
  void aFilterListsExactlyTheItemsThatCarryTheTags(String filter, List<String> expectedNames) {
    assertThat(namesOf(pageAt(client, papersChildren + "?" + filter, acmeMember())))
        .containsExactlyElementsOf(expectedNames);
  }

  @ParameterizedTest
  @ValueSource(strings = {"tag=Urgent", "tagAny=Urgent&tagAny=Paid", "untagged=true", "tag=Paid&sort=-name"})
  @DisplayName("a filtered listing walked one item a page lists what one page lists")
  void aFilteredListingIsWalkedByItsCursor(String filter) {
    List<String> inOnePage = namesOf(pageAt(client, papersChildren + "?" + filter, acmeMember()));

    assertThat(namesWalking(client, papersChildren + "?" + filter + "&limit=1", acmeMember()))
        .isNotEmpty()
        .containsExactlyElementsOf(inOnePage);
  }

  @Test
  @DisplayName("an item that carries two of the tags asked for is listed once, also in the order of the closest name")
  void anItemCarryingTwoOfTheTagsIsListedOnceBesideASearch() {
    assertThat(namesOf(pageAt(client, papersChildren + "?tagAny=Urgent&tagAny=Paid&q=a.txt", acmeMember())))
        .containsOnlyOnce("a.txt");
  }

  @Test
  @DisplayName("the items below a folder and the top-level folders are filtered alike")
  void descendantsAndTopLevelFoldersAreFilteredAlike() {
    long archive = fixtures.idOf(ACME, "Archive");
    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'deep.txt')");
    tagged("deep.txt", "Paid");
    tagged("Papers", "Paid");

    assertThat(namesOf(pageAt(client, descendantsPath(papers) + "?tag=Paid", acmeMember())))
        .containsExactlyInAnyOrder("a.txt", "b.txt", "deep.txt");
    assertThat(namesOf(pageAt(client, TOP_LEVEL + "?tag=Paid", acmeMember()))).containsExactly("Papers");
    assertThat(namesOf(pageAt(client, TOP_LEVEL + "?untagged=true", acmeMember()))).isEmpty();
  }

  @Test
  @DisplayName("an item the caller may list but not read is in no tag filter's listing: its tags are not the caller's")
  void anItemTheCallerMayOnlyListIsInNoTagFiltersListing() {
    fixtures.writePolicy(fixtures.idOf(ACME, "a.txt"), EVERYONE, LEVEL_LIST);
    fixtures.writePolicy(fixtures.idOf(ACME, "c.txt"), EVERYONE, LEVEL_LIST);

    assertThat(namesOf(pageAt(client, papersChildren, acmeMember()))).contains("a.txt", "c.txt");
    assertThat(namesOf(pageAt(client, papersChildren + "?tag=Urgent", acmeMember())))
        .containsExactly("Archive", "d.txt");
    assertThat(namesOf(pageAt(client, papersChildren + "?tagAny=Paid", acmeMember()))).containsExactly("b.txt");
    assertThat(namesOf(pageAt(client, papersChildren + "?untagged=true", acmeMember()))).isEmpty();
  }

  @Test
  @DisplayName("another company's tag of the same name is not the company's")
  void anotherCompanysTagOfTheSameNameIsNotTheCompanys() {
    fixtures.insertGlobex();
    fixtures.run("insert into tag (company_id, name, created_by) values (2, 'Foreign', 'seed')");

    assertThat(namesOf(pageAt(client, papersChildren + "?tag=Foreign", acmeMember()))).isEmpty();
  }

  @Test
  @DisplayName("a cursor issued under one tag belongs to another query under another")
  void aCursorIssuedUnderOneTagBelongsToAnotherQueryUnderAnother() {
    String cursorUnderUrgent = pageAt(client, papersChildren + "?tag=Urgent&limit=1", acmeMember()).getNextCursor();

    expectRefusal(
        client, papersChildren + "?tag=Paid&limit=1&cursor=" + cursorUnderUrgent, acmeMember(),
        CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(
        client, papersChildren + "?tagAny=Urgent&limit=1&cursor=" + cursorUnderUrgent, acmeMember(),
        CURSOR_OF_ANOTHER_QUERY);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "untagged=false", "untagged=true&tag=Urgent", "untagged=true&tagAny=Urgent", "tag=",
      "tag=1&tag=2&tag=3&tag=4&tag=5&tag=6&tag=7&tag=8&tag=9&tag=10&tag=11", "tag=" + "x"})
  void aFilterOutsideItsBoundsIsRefused(String filter) {
    if (filter.equals("tag=x")) {
      filter = "tag=" + "x".repeat(256);
    }

    expectRefusal(client, papersChildren + "?" + filter, acmeMember(), INVALID_REQUEST);
  }

  @ParameterizedTest
  @ValueSource(strings = {"tag=a\tb", "tagAny= ", "tag=a\u0000b"})
  void aNameNoTagCanHaveIsRefused(String filter) {
    expectRefusal(client, papersChildren + "?" + filter, acmeMember(), INVALID_NAME);
  }

  private void tagged(String itemName, String tagName) {
    fixtures.run("""
        insert into item_tag (company_id, node_id, tag_id, attached_by)
        select 1, node.node_id, tag.tag_id, 'seed' from node, tag
        where node.name = '%s' and tag.name = '%s'
        """.formatted(itemName, tagName));
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CURSOR_OF_ANOTHER_QUERY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.net.URI;
import java.util.List;
import java.util.Map;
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
@DisplayName("Listings searched by user metadata")
class MetadataSearchIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private String projectsChildren;

  @BeforeEach
  void seedItemsWithMetadata() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner, user_metadata) values
          (1, %1$d, 0, 'apollo-folder', 'seed', 'seed', '{"project": "apollo"}'),
          (1, %1$d, 1, 'apollo-draft.txt', 'seed', 'seed', '{"project": "apollo", "status": "draft"}'),
          (1, %1$d, 1, 'apollo-final.txt', 'seed', 'seed', '{"project": "apollo", "status": "final"}'),
          (1, %1$d, 1, 'gemini-draft.txt', 'seed', 'seed', '{"project": "gemini", "status": "draft"}'),
          (1, %1$d, 1, 'linked.txt', 'seed', 'seed', '{"source": "https://example.org/a?b=c", "note": "say \\"hi\\""}'),
          (1, %1$d, 1, 'plain.txt', 'seed', 'seed', '{}'),
          (1, %1$d, 1, 'berlin.txt', 'seed', 'seed', '{"city": "Berlin, Mitte"}'),
          (1, %1$d, 1, 'two-pairs.txt', 'seed', 'seed', '{"a": "1", "b": "2"}'),
          (1, %1$d, 1, 'one-pair.txt', 'seed', 'seed', '{"a": "1,b:2"}')
        """.formatted(projects));
    projectsChildren = childrenPath(projects);
  }

  @Test
  @DisplayName("an item carries its metadata, an empty map when it has none")
  void anItemCarriesItsMetadata() {
    NodePage wholeFolder = pageAt(client, projectsChildren, alice());

    assertThat(wholeFolder.getItems()).extracting(Node::getName, Node::getMetadata).contains(
        tuple("apollo-draft.txt", Map.of("project", "apollo", "status", "draft")),
        tuple("plain.txt", Map.of()));
  }

  static Stream<Arguments> searchesByPairs() {
    return Stream.of(
        Arguments.of("metadata=project:apollo", List.of("apollo-folder", "apollo-draft.txt", "apollo-final.txt")),
        Arguments.of("metadata=project:apollo&metadata=status:draft", List.of("apollo-draft.txt")),
        Arguments.of("metadata=status:draft", List.of("apollo-draft.txt", "gemini-draft.txt")),
        Arguments.of("metadata=project:apollo&metadata=project:gemini", List.of()),
        Arguments.of("metadata=project:APOLLO", List.of()),
        Arguments.of("metadata=source:https://example.org/a?b=c", List.of("linked.txt")),
        Arguments.of("metadata=note:say \"hi\"", List.of("linked.txt")),
        Arguments.of("metadata=project:", List.of()),
        Arguments.of("metadata=city:Berlin, Mitte", List.of("berlin.txt")),
        Arguments.of("metadata=a:1,b:2", List.of("one-pair.txt")),
        Arguments.of("metadata=a:1,b:2&metadata=a:1,b:2", List.of("one-pair.txt")),
        Arguments.of("metadata=a:1&metadata=b:2", List.of("two-pairs.txt")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("searchesByPairs")
  @DisplayName("a search lists exactly the items holding every pair, folders by their own metadata")
  void aSearchListsExactlyTheItemsHoldingEveryPair(String search, List<String> expectedNames) {
    NodePage matches = pageAt(client, projectsChildren + "?" + search, alice());

    assertThat(namesOf(matches)).containsExactlyElementsOf(expectedNames);
  }

  @Test
  @DisplayName("a pair the database accepts is searchable though its characters each take two UTF-16 units")
  void aPairOfCharactersOutsideTheBasicPlaneIsSearchable() {
    String longestValue = "\uD83D\uDE00".repeat(256);
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner, user_metadata)
        select 1, parent_id, 1, 'smileys.txt', 'seed', 'seed', jsonb_build_object('mood', '%s')
        from node where name = 'plain.txt'
        """.formatted(longestValue));

    NodePage matches = pageAt(client, projectsChildren + "?metadata=mood:" + longestValue, alice());

    assertThat(namesOf(matches)).containsExactly("smileys.txt");
  }

  @Test
  @DisplayName("a caller who may only list sees each item's actors but not its metadata")
  void aCallerWhoMayOnlyListSeesActorsButNotMetadata() {
    NodePage listedOnly = pageAt(client, projectsChildren, holdingOnly(alice(), "list"));

    assertThat(listedOnly.getItems()).isNotEmpty().allSatisfy(item -> {
      assertThat(item.getMetadata()).isEmpty();
      assertThat(item.getCreatedBy()).isNotNull();
      assertThat(item.getModifiedBy()).isNotNull();
    });
  }

  @Test
  @DisplayName("a metadata search finds nothing the caller cannot read, so it reveals no hidden pair")
  void aMetadataSearchFindsNothingTheCallerCannotRead() {
    NodePage listOnlySearch = pageAt(client, projectsChildren + "?metadata=project:apollo", holdingOnly(alice(), "list"));

    assertThat(listOnlySearch.getItems()).isEmpty();
  }

  @Test
  @DisplayName("a cursor issued for one metadata search belongs to another query under another")
  void aCursorIssuedForOneMetadataSearchBelongsToAnotherQueryUnderAnother() {
    String apolloCursor = pageAt(client, projectsChildren + "?metadata=project:apollo&limit=1", alice()).getNextCursor();

    expectRefusal(client, projectsChildren + "?metadata=status:draft&limit=1&cursor=" + apolloCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
  }

  static Stream<String> pairsOutsideTheirForm() {
    return Stream.of(
        "metadata=project",
        "metadata=:apollo",
        "metadata=" + "k".repeat(129) + ":v",
        "metadata=k:" + "v".repeat(257),
        "metadata=a:1&metadata=b:2&metadata=c:3&metadata=d:4&metadata=e:5&metadata=f:6");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("pairsOutsideTheirForm")
  @DisplayName("a pair outside its form, or a sixth pair, answers invalid-request")
  void aPairOutsideItsFormAnswersInvalidRequest(String search) {
    expectRefusal(client, projectsChildren + "?" + search, alice(), INVALID_REQUEST);
  }

  @ParameterizedTest
  @ValueSource(strings = {"metadata=project:%00", "metadata=pro%00ject:apollo"})
  @DisplayName("a pair holding a NUL character answers invalid-request: the database stores none in text")
  void aPairHoldingANulCharacterAnswersInvalidRequest(String search) {
    client.mutateWith(alice()).get().uri(URI.create(projectsChildren + "?" + search)).exchange()
        .expectStatus().isEqualTo(HttpStatus.BAD_REQUEST)
        .expectBody().jsonPath("$.type").isEqualTo(INVALID_REQUEST);
  }
}

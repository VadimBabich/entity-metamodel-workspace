package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Keyset paging with a signed cursor")
class FolderPagingIT {

  private static final String FRANK = "sub-frank";
  private static final String INVALID_CURSOR = ProblemTypes.BASE + "invalid-cursor";
  private static final String CURSOR_OF_ANOTHER_QUERY = ProblemTypes.BASE + "cursor-of-another-query";
  private static final String INVALID_REQUEST = ProblemTypes.BASE + "invalid-request";
  private static final int WALKING_PAGE_SIZE = 2;
  private static final List<String> PROJECTS_IN_ORDER =
      List.of("alpha", "beta", "gamma", "a.txt", "b.txt", "c.txt", "d.txt");
  private static final List<String> TOP_LEVEL_IN_ORDER = List.of("Archive", "Budget", "Clients", "Designs", "Projects");

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long designs;
  private String projectsChildren;
  private String designsChildren;

  @BeforeEach
  void seedFoldersUnderTheDefaultPolicy() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.writeDefaultPolicy(ACME);
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %1$d, 0, 'Projects', 'seed', 'seed'),
          (1, %1$d, 0, 'Archive', 'seed', 'seed'),
          (1, %1$d, 0, 'Budget', 'seed', 'seed'),
          (1, %1$d, 0, 'Clients', 'seed', 'seed'),
          (1, %1$d, 0, 'Designs', 'seed', 'seed')
        """.formatted(fixtures.rootOf(ACME)));
    projects = fixtures.idOf(ACME, "Projects");
    designs = fixtures.idOf(ACME, "Designs");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %1$d, 1, 'd.txt', 'seed', 'seed'),
          (1, %1$d, 0, 'beta', 'seed', 'seed'),
          (1, %1$d, 1, 'a.txt', 'seed', 'seed'),
          (1, %1$d, 0, 'gamma', 'seed', 'seed'),
          (1, %1$d, 1, 'c.txt', 'seed', 'seed'),
          (1, %1$d, 0, 'alpha', 'seed', 'seed'),
          (1, %1$d, 1, 'b.txt', 'seed', 'seed'),
          (1, %2$d, 1, 'sketch.png', 'seed', 'seed')
        """.formatted(projects, designs));
    projectsChildren = childrenPath(projects);
    designsChildren = childrenPath(designs);
  }

  @Test
  @DisplayName("keyset: walking a folder page by page returns every child once, in the listing order")
  void walkingAFolderPageByPageReturnsEveryChildOnceInOrder() {
    assertThat(namesWalking(projectsChildren, alice())).containsExactlyElementsOf(PROJECTS_IN_ORDER);
  }

  @Test
  @DisplayName("keyset: walking the top level page by page returns every folder once, by name")
  void walkingTheTopLevelPageByPageReturnsEveryFolderOnceInOrder() {
    assertThat(namesWalking(TOP_LEVEL, alice())).containsExactlyElementsOf(TOP_LEVEL_IN_ORDER);
  }

  @Test
  @DisplayName("slice: the last page carries no next cursor, every other page does")
  void onlyAPageWithMoreToFollowCarriesANextCursor() {
    NodePage firstPage = pageAt(client, projectsChildren + "?limit=4", alice());
    NodePage lastPage = pageAt(client, projectsChildren + "?limit=4&cursor=" + firstPage.getNextCursor(), alice());
    NodePage wholeFolder = pageAt(client, projectsChildren + "?limit=7", alice());

    assertThat(firstPage.getNextCursor()).isNotBlank();
    assertThat(namesOf(lastPage)).containsExactly("b.txt", "c.txt", "d.txt");
    assertThat(lastPage.getNextCursor()).isNull();
    assertThat(wholeFolder.getNextCursor()).isNull();
  }

  @Test
  @DisplayName("keyset: the limit may change between pages")
  void theLimitMayChangeBetweenPages() {
    NodePage firstPage = pageAt(client, projectsChildren + "?limit=2", alice());
    NodePage secondPage = pageAt(client, projectsChildren + "?limit=3&cursor=" + firstPage.getNextCursor(), alice());

    assertThat(namesOf(secondPage)).containsExactly("gamma", "a.txt", "b.txt");
  }

  @Test
  @DisplayName("keyset: a child added between pages is never listed twice")
  void aChildAddedBetweenPagesIsNeverListedTwice() {
    NodePage firstPage = pageAt(client, projectsChildren + "?limit=3", alice());
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %1$d, 0, 'aardvark', 'seed', 'seed'),
          (1, %1$d, 1, 'e.txt', 'seed', 'seed')
        """.formatted(projects));

    List<String> names = new ArrayList<>(namesOf(firstPage));
    names.addAll(namesWalkingFrom(projectsChildren, 3, firstPage.getNextCursor(), alice()));

    assertThat(names).doesNotHaveDuplicates().contains("e.txt").doesNotContain("aardvark");
  }

  @Test
  @DisplayName("a cursor reused by another caller belongs to another query")
  void aCursorReusedByAnotherCallerBelongsToAnotherQuery() {
    String alicesCursor = pageAt(client, projectsChildren + "?limit=2", alice()).getNextCursor();

    expectRefusal(projectsChildren + "?limit=2&cursor=" + alicesCursor, frank(), CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  @DisplayName("a cursor reused on another folder, or between a folder and the top level, belongs to another query")
  void aCursorReusedOnAnotherListingBelongsToAnotherQuery() {
    String projectsCursor = pageAt(client, projectsChildren + "?limit=2", alice()).getNextCursor();
    String topLevelCursor = pageAt(client, TOP_LEVEL + "?limit=2", alice()).getNextCursor();

    expectRefusal(designsChildren + "?cursor=" + projectsCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(TOP_LEVEL + "?cursor=" + projectsCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(projectsChildren + "?cursor=" + topLevelCursor, alice(), CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  @DisplayName("exists: a cursor whose item was trashed between pages is invalid, never an empty page")
  void aCursorWhoseItemWasTrashedIsInvalid() {
    NodePage firstPage = pageAt(client, projectsChildren + "?limit=2", alice());
    fixtures.run("update node set deleted_at = now() where name = 'beta'");

    expectRefusal(projectsChildren + "?limit=2&cursor=" + firstPage.getNextCursor(), alice(), INVALID_CURSOR);
  }

  @Test
  @DisplayName("a cursor whose item moved to another folder between pages is invalid")
  void aCursorWhoseItemMovedToAnotherFolderIsInvalid() {
    NodePage firstPage = pageAt(client, projectsChildren + "?limit=2", alice());
    fixtures.run("update node set parent_id = %d where name = 'beta'".formatted(designs));

    expectRefusal(projectsChildren + "?limit=2&cursor=" + firstPage.getNextCursor(), alice(), INVALID_CURSOR);
  }

  @Test
  @DisplayName("a cursor for a folder the caller may no longer list answers 404 before the cursor is read")
  void aCursorForAFolderNoLongerListableIsNotFound() {
    NodePage firstPage = pageAt(client, projectsChildren + "?limit=2", alice());
    hideFromEveryone(projects);

    client.mutateWith(alice()).get().uri(projectsChildren + "?cursor=" + firstPage.getNextCursor()).exchange()
        .expectStatus().isNotFound()
        .expectBody().jsonPath("$.type").isEqualTo(ProblemTypes.ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("a top-level cursor whose folder was hidden from the caller is invalid")
  void aTopLevelCursorWhoseFolderIsNoLongerVisibleIsInvalid() {
    NodePage firstPage = pageAt(client, TOP_LEVEL + "?limit=2", alice());
    hideFromEveryone(fixtures.idOf(ACME, "Budget"));

    expectRefusal(TOP_LEVEL + "?limit=2&cursor=" + firstPage.getNextCursor(), alice(), INVALID_CURSOR);
  }

  @Test
  @DisplayName("a tampered or empty cursor is invalid; one longer than any cursor is outside the parameter's range")
  void textThatIsNotACursorIsRefused() {
    String cursor = pageAt(client, projectsChildren + "?limit=2", alice()).getNextCursor();
    assertThat(cursor).isNotNull();

    String tampered = cursor.substring(0, 10) + flipped(cursor.charAt(10)) + cursor.substring(11);

    expectRefusal(projectsChildren + "?cursor=" + tampered, alice(), INVALID_CURSOR);
    expectRefusal(projectsChildren + "?cursor=", alice(), INVALID_CURSOR);
    expectRefusal(projectsChildren + "?cursor=" + cursor + "A", alice(), INVALID_REQUEST);
  }

  private void hideFromEveryone(long nodeId) {
    fixtures.run("""
        insert into acl.access_policy (company_id, node_id, attributes, level) values (1, %d, '{}', 0)
        """.formatted(nodeId));
  }

  private List<String> namesWalking(String path, JwtMutator caller) {
    NodePage firstPage = pageAt(client, path + "?limit=" + WALKING_PAGE_SIZE, caller);
    List<String> names = new ArrayList<>(namesOf(firstPage));

    names.addAll(namesWalkingFrom(path, WALKING_PAGE_SIZE, firstPage.getNextCursor(), caller));
    return names;
  }

  private List<String> namesWalkingFrom(String path, int limit, @Nullable String firstCursor, JwtMutator caller) {
    List<String> names = new ArrayList<>();
    String cursor = firstCursor;

    while (cursor != null) {
      NodePage page = pageAt(client, path + "?limit=" + limit + "&cursor=" + cursor, caller);
      names.addAll(namesOf(page));
      cursor = page.getNextCursor();
    }

    return names;
  }

  private void expectRefusal(String pathAndQuery, JwtMutator caller, String problemType) {
    client.mutateWith(caller).get().uri(pathAndQuery).exchange()
        .expectStatus().isEqualTo(HttpStatus.BAD_REQUEST)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody().jsonPath("$.type").isEqualTo(problemType);
  }

  private static List<String> namesOf(NodePage page) {
    List<String> names = new ArrayList<>();

    for (Node item : page.getItems()) {
      names.add(item.getName());
    }

    return names;
  }

  private static char flipped(char cursorCharacter) {
    if (cursorCharacter == 'A') {
      return 'B';
    }

    return 'A';
  }

  private static JwtMutator frank() {
    return TestCallers.memberOf(ACME, FRANK);
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.treePath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.vadimbabich.workspace.contract.model.FolderTree;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.TreeFolder;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("The bounded tree: the folders below a folder that browsing reaches")
class FolderTreeIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  TreeProperties treeProperties;

  private long projects;
  private long alpha;
  private long closed;

  @BeforeEach
  void seedATreeWithAClosedAndATrashedFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    insertInto(projects, """
        (0, 'Alpha', null),
        (0, 'Closed', null),
        (0, 'Gone', now()),
        (0, 'Leaf', null),
        (1, 'readme.txt', null)
        """);
    alpha = fixtures.idOf(ACME, "Alpha");
    closed = fixtures.idOf(ACME, "Closed");
    insertInto(alpha, "(0, 'Deep', null), (1, 'alpha.txt', null)");
    long deep = fixtures.idOf(ACME, "Deep");
    insertInto(deep, "(0, 'Deepest', null)");
    insertInto(closed, "(0, 'Inside closed', null)");
    insertInto(fixtures.idOf(ACME, "Gone"), "(0, 'Below gone', null)");
    insertInto(fixtures.idOf(ACME, "Leaf"), "(0, 'Trashed twig', now()), (1, 'leaf.txt', null)");

    fixtures.writePolicy(closed, "{}", 0);
    fixtures.writePolicy(deep, attributesOf(ALICE), 4);
  }

  @Test
  @DisplayName("holds the folders of two levels by default, nearest level first, each with its parent and level")
  void holdsTheFoldersOfTwoLevelsByDefault() {
    FolderTree tree = treeOf(projects, "", alice());

    assertThat(tree.getFolders())
        .extracting(TreeFolder::getName, TreeFolder::getParentId, TreeFolder::getDepth)
        .containsExactly(
            tuple("Alpha", wireIdOf(projects), 1), tuple("Leaf", wireIdOf(projects), 1), tuple("Deep", wireIdOf(alpha), 2));
    assertThat(tree.getTruncated()).isFalse();
  }

  @Test
  @DisplayName("holds as many levels as the depth asks for")
  void holdsAsManyLevelsAsTheDepthAsksFor() {
    assertThat(treeOf(projects, "?depth=1", alice()).getFolders()).extracting(TreeFolder::getName)
        .containsExactly("Alpha", "Leaf");
    assertThat(treeOf(projects, "?depth=3", alice()).getFolders()).extracting(TreeFolder::getName)
        .containsExactly("Alpha", "Leaf", "Deep", "Deepest");
  }

  @Test
  @DisplayName("says which folders have subfolders the caller may list, in the tree or below it")
  void saysWhichFoldersHaveSubfoldersTheCallerMayList() {
    FolderTree oneLevel = treeOf(projects, "?depth=1", alice());
    FolderTree threeLevels = treeOf(projects, "?depth=3", alice());

    assertThat(oneLevel.getFolders()).extracting(TreeFolder::getName, TreeFolder::getHasSubfolders)
        .containsExactly(tuple("Alpha", true), tuple("Leaf", false));
    assertThat(threeLevels.getFolders()).extracting(TreeFolder::getName, TreeFolder::getHasSubfolders)
        .containsExactly(tuple("Alpha", true), tuple("Leaf", false), tuple("Deep", true), tuple("Deepest", false));
  }

  @Test
  @DisplayName("a subfolder granted to another caller alone is neither held nor counted as a subfolder")
  void aSubfolderGrantedToAnotherCallerAloneIsNeitherHeldNorCounted() {
    FolderTree heidisTree = treeOf(projects, "?depth=3", heidi());

    assertThat(heidisTree.getFolders()).extracting(TreeFolder::getName, TreeFolder::getHasSubfolders)
        .containsExactly(tuple("Alpha", false), tuple("Leaf", false));
  }

  static Stream<JwtMutator> callersOfDifferentReach() {
    return Stream.of(alice(), heidi(), holdingOnly(alice(), "list"));
  }

  @ParameterizedTest
  @MethodSource("callersOfDifferentReach")
  @DisplayName("holds exactly the folders that walking the children listings reaches within the depth")
  void holdsExactlyTheFoldersThatWalkingTheChildrenListingsReaches(JwtMutator caller) {
    List<String> reachedByBrowsing = new ArrayList<>();
    collectFoldersByBrowsing(wireIdOf(projects), 3, caller, reachedByBrowsing);

    FolderTree tree = treeOf(projects, "?depth=3", caller);

    assertThat(tree.getFolders()).extracting(TreeFolder::getId)
        .containsExactlyInAnyOrderElementsOf(reachedByBrowsing);
  }

  @Test
  @DisplayName("a level that would pass the folder limit is left out whole, and the tree says it was truncated")
  void aLevelThatWouldPassTheFolderLimitIsLeftOutWhole() {
    insertInto(projects, "(0, 'Wide', null)");
    long wide = fixtures.idOf(ACME, "Wide");
    int twoUnderTheLimit = treeProperties.folderLimit() - 2;
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select 1, %d, 0, 'wide-' || lpad(branch::text, 4, '0'), 'seed', 'seed'
        from generate_series(1, %d) as branch
        """.formatted(wide, twoUnderTheLimit));

    FolderTree wholeTree = treeOf(wide, "?depth=1", alice());
    FolderTree cutTree = treeOf(projects, "?depth=2", alice());

    assertThat(wholeTree.getFolders()).hasSize(twoUnderTheLimit);
    assertThat(wholeTree.getTruncated()).isFalse();
    assertThat(cutTree.getFolders()).extracting(TreeFolder::getName, TreeFolder::getHasSubfolders)
        .containsExactly(tuple("Alpha", true), tuple("Leaf", false), tuple("Wide", true));
    assertThat(cutTree.getTruncated()).isTrue();
  }

  @Test
  @DisplayName("a folder the caller may not list, a file and an unknown id answer item-not-found")
  void aFolderTheCallerMayNotListAFileAndAnUnknownIdAnswerItemNotFound() {
    long aFile = fixtures.idOf(ACME, "readme.txt");

    for (long notAListableFolder : List.of(closed, aFile, 9_000_000_000L)) {
      client.mutateWith(alice()).get().uri(treePath(notAListableFolder)).exchange()
          .expectStatus().isNotFound()
          .expectBody().jsonPath("$.type").isEqualTo(ITEM_NOT_FOUND);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"depth=0", "depth=11", "depth=two", "limit=5"})
  @DisplayName("a depth outside 1 to 10, or a parameter the tree does not take, answers invalid-request")
  void aDepthOutsideItsRangeAnswersInvalidRequest(String query) {
    expectRefusal(client, treePath(projects) + "?" + query, alice(), INVALID_REQUEST);
  }

  @Test
  @DisplayName("is refused without a token, and without the list role")
  void isRefusedWithoutATokenAndWithoutTheListRole() {
    client.get().uri(treePath(projects)).exchange().expectStatus().isUnauthorized();
    client.mutateWith(holdingOnly(alice(), "read")).get().uri(treePath(projects)).exchange()
        .expectStatus().isForbidden();
  }

  private void collectFoldersByBrowsing(String folderId, int levelsLeft, JwtMutator caller, List<String> reached) {
    if (levelsLeft == 0) {
      return;
    }

    for (Node child : pageAt(client, childrenPath(folderId) + "?limit=100", caller).getItems()) {
      if (child.getKind() == NodeKind.FOLDER && child.getCapabilities().getList()) {
        reached.add(child.getId());
        collectFoldersByBrowsing(child.getId(), levelsLeft - 1, caller, reached);
      }
    }
  }

  private FolderTree treeOf(long folderId, String query, JwtMutator caller) {
    FolderTree tree = client.mutateWith(caller).get().uri(treePath(folderId) + query).exchange()
        .expectStatus().isOk()
        .expectBody(FolderTree.class)
        .returnResult().getResponseBody();

    assertThat(tree).isNotNull();
    return tree;
  }

  private void insertInto(long parentId, String rowsOfKindNameAndTrashTime) {
    fixtures.insertChildren(parentId, "kind_rank, name, deleted_at", rowsOfKindNameAndTrashTime);
  }
}

package io.github.vadimbabich.workspace.access;

import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;

// One tree in which the owner's place decides every row: Owned is closed to everyone by its own policy, which does
// not lower its owner; Open is open to everyone and holds the owner's items, each closed by a policy of its own;
// Hidden is closed and holds one item of the owner's. Each view is read as the owner, as a stand-in and as a caller
// who is neither, and a view that forgot the stand-in would answer the stand-in as it answers the last.
@WorkspaceIntegrationTest
@DisplayName("The stand-in in every access view")
class StandInIT {

  private static final int ROLE_ASSIGN = 5;
  private static final String OWNER = "u1";
  private static final String ANOTHER_USER = "u2";
  private static final String STAND_IN = "s";
  private static final Map<String, String> EVERYONE = Map.of();
  private static final int NOTHING = 0;
  private static final int DELETE = 4;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private AccessTree company;
  private long owned;
  private long open;
  private long trashedInOwned;
  private long trashedInOpen;

  @BeforeEach
  void growTheTree() {
    fixtures.deleteAllRows().block();
    company = AccessTree.createdIn(fixtures, "acme");
    company.addPolicy(company.root(), EVERYONE, DELETE);

    AccessTree.Item ownedFolder = closed(company.addFolder(company.root(), OWNER));
    company.addFile(ownedFolder, OWNER);
    company.addFile(ownedFolder, ANOTHER_USER);
    AccessTree.Item anothersFolderInOwned = company.addFolder(ownedFolder, ANOTHER_USER);
    company.addFile(anothersFolderInOwned, ANOTHER_USER);
    AccessTree.Item trashedFileInOwned = company.addFile(ownedFolder, OWNER);
    company.trash(trashedFileInOwned);

    AccessTree.Item openFolder = company.addFolder(company.root(), ANOTHER_USER);
    AccessTree.Item ownersFolderInOpen = closed(company.addFolder(openFolder, OWNER));
    company.addFile(ownersFolderInOpen, ANOTHER_USER);
    closed(company.addFile(openFolder, OWNER));
    AccessTree.Item trashedFileInOpen = closed(company.addFile(openFolder, OWNER));
    company.trash(trashedFileInOpen);

    AccessTree.Item hiddenFolder = closed(company.addFolder(company.root(), ANOTHER_USER));
    company.addFile(hiddenFolder, OWNER);

    owned = ownedFolder.id();
    open = openFolder.id();
    trashedInOwned = trashedFileInOwned.id();
    trashedInOpen = trashedFileInOpen.id();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("accessViews")
  @DisplayName("a stand-in is given what the inactive owner would be, and another caller is not")
  void aStandInIsGivenWhatTheInactiveOwnerWouldBe(String view, String rowsOfTheView) {
    String query = queryFor(rowsOfTheView);

    company.recordUser(OWNER, AccessTree.UserRow.ACTIVE);
    List<String> asTheOwner = rowsReadAs(caller(OWNER), query);
    List<String> asAStandInForAnActiveOwner = rowsReadAs(standIn(), query);

    company.recordUser(OWNER, AccessTree.UserRow.MARKED_INACTIVE);
    List<String> asAStandIn = rowsReadAs(standIn(), query);
    List<String> asAnotherCaller = rowsReadAs(caller(STAND_IN), query);

    assertThat(asAStandIn).isEqualTo(asTheOwner);
    assertThat(asAnotherCaller).isNotEqualTo(asTheOwner);
    assertThat(asAStandInForAnActiveOwner).isEqualTo(asAnotherCaller);
  }

  @Test
  @DisplayName("a row's level is worked out in the listing's own plan: no function is called for each row")
  void aRowsLevelIsWorkedOutInTheListingsOwnPlan() {
    String explainedListing = """
        explain (verbose, costs off)
        select item.node_id, allowed.can_read
        from node item
        join acl.node_permission allowed
          on allowed.node_id = item.node_id
         and allowed.parent_id = item.parent_id
         and allowed.company_id = item.company_id
        where item.parent_id = %d
        """.formatted(open);

    List<String> planLines = rowsReadAs(caller(ANOTHER_USER), explainedListing);
    String planOfAListing = String.join("\n", planLines);

    assertThat(planOfAListing)
        .contains("owner_is_inactive")
        .doesNotContain("granted_level(", "child_data_level(", "holds_owners_place(");
  }

  static Stream<Arguments> accessViews() {
    return Stream.of(
        Arguments.of("an item's permission", "acl.node_permission view_row"),
        Arguments.of("a subtree's permissions", "acl.subtree_permission view_row where root_id in (:owned, :open)"),
        Arguments.of("the shared items' permissions", "acl.shared_permission view_row"),
        Arguments.of("the trash's permissions", "acl.trash_permission view_row"),
        Arguments.of("the permission to restore",
            "acl.restore_permission view_row where node_id in (:trashedInOwned, :trashedInOpen)"),
        Arguments.of("the permission to remove", "acl.removal_permission view_row where node_id in (:owned, :open)"),
        Arguments.of("the permission to move", "acl.move_permission view_row where node_id in (:owned, :open)"),
        Arguments.of("a folder's subfolders", "acl.folder_branch view_row where node_id in (:owned, :open)"));
  }

  private String queryFor(String rowsOfTheView) {
    String rowsOfThisTree = rowsOfTheView
        .replace(":owned", Long.toString(owned))
        .replace(":open", Long.toString(open))
        .replace(":trashedInOwned", Long.toString(trashedInOwned))
        .replace(":trashedInOpen", Long.toString(trashedInOpen));

    return "select row_to_json(view_row)::text from " + rowsOfThisTree + " order by 1";
  }

  private List<String> rowsReadAs(CallerSettings caller, String query) {
    List<String> rows = callers.readAs(caller, query, row -> Objects.requireNonNull(row.get(0, String.class)))
        .collectList()
        .block();

    return Objects.requireNonNull(rows);
  }

  private AccessTree.Item closed(AccessTree.Item item) {
    company.addPolicy(item, EVERYONE, NOTHING);

    return item;
  }

  private CallerSettings caller(String sub) {
    return new CallerSettings(sub, company.companyId(), attributesOf(sub), ROLE_ASSIGN, false);
  }

  private CallerSettings standIn() {
    return new CallerSettings(STAND_IN, company.companyId(), attributesOf(STAND_IN), ROLE_ASSIGN, true);
  }
}

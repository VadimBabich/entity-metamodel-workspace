package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.organizationClaimFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.Capabilities;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.QueryPreviewLog.QueryPreview;
import io.github.vadimbabich.workspace.support.QueryPreviewLog;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.r2dbc.spi.Readable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Folder listings through policies")
class FolderListingIT {

  private static final String HEIDI_NAME = "Heidi Hansen";
  private static final String GLOBEX = "globex";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long projects;
  private long plans;
  private long notes;
  private long hidden;
  private long trashed;
  private long globexFolder;

  @BeforeEach
  void seedTwoCompaniesWithFolders() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.writeDefaultPolicy(ACME);
    fixtures.writeDefaultPolicy(GLOBEX);

    long acmeRoot = fixtures.rootOf(ACME);
    long globexRoot = fixtures.rootOf(GLOBEX);
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner, deleted_at) values
          (1, %1$d, 0, 'Projects', '%3$s', '%3$s', null),
          (1, %1$d, 0, 'Hidden', 'seed', 'seed', null),
          (1, %1$d, 0, 'Trashed', 'seed', 'seed', now()),
          (2, %2$d, 0, 'Globex', 'seed', 'seed', null)
        """.formatted(acmeRoot, globexRoot, ALICE));
    projects = fixtures.idOf(ACME, "Projects");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %1$d, 0, 'Plans', 'seed', 'seed'),
          (1, %1$d, 1, 'notes.txt', 'seed', 'seed')
        """.formatted(projects));

    plans = fixtures.idOf(ACME, "Plans");
    notes = fixtures.idOf(ACME, "notes.txt");
    hidden = fixtures.idOf(ACME, "Hidden");
    trashed = fixtures.idOf(ACME, "Trashed");
    globexFolder = fixtures.idOf(GLOBEX, "Globex");
    fixtures.writePolicy(hidden, "{}", 0);
  }

  @Test
  @DisplayName("the default policy lists the company's live folders, with every capability the caller's role allows")
  void theDefaultPolicyListsTheCompanysFoldersWithTheRolesCapabilities() {
    List<Node> topLevel = topLevelFolders(heidi());

    assertThat(topLevel).extracting(Node::getName).containsExactly("Projects");
    assertThat(topLevel.getFirst().getCapabilities())
        .isEqualTo(new Capabilities(true, true, true, true, false));
  }

  @Test
  void theCallersRoleCapsWhatThePolicyGives() {
    List<Node> children = childrenOf(projects, holdingOnly(heidi(), "list", "read"));

    assertThat(children).extracting(Node::getName).containsExactly("Plans", "notes.txt");
    assertThat(children.get(0).getCapabilities()).isEqualTo(new Capabilities(true, true, false, false, false));
    assertThat(children.get(1).getCapabilities()).isEqualTo(new Capabilities(false, true, false, false, false));
  }

  @Test
  void aPolicyOnAFolderDecidesForWhatLiesBeneathIt() {
    fixtures.writePolicy(projects, "{}", 2);

    List<Node> children = childrenOf(projects, heidi());

    assertThat(children).extracting(Node::getCapabilities)
        .containsExactly(new Capabilities(true, true, false, false, false),
            new Capabilities(false, true, false, false, false));
  }

  @Test
  void anItemsOwnPolicyReplacesTheFoldersWiderOrNarrower() {
    fixtures.writePolicy(projects, "{}", 2);
    fixtures.writePolicy(plans, "{}", 1);
    fixtures.writePolicy(notes, "{}", 3);

    List<Node> children = childrenOf(projects, heidi());

    assertThat(children.get(0).getCapabilities()).isEqualTo(new Capabilities(true, false, false, false, false));
    assertThat(children.get(1).getCapabilities()).isEqualTo(new Capabilities(false, true, true, false, false));
  }

  @Test
  void aFolderHiddenFromTheCallerIsNotFoundAndNotListed() {
    expectNotFound(hidden, heidi());
    assertThat(topLevelFolders(heidi())).extracting(Node::getName).doesNotContain("Hidden");
  }

  @Test
  @DisplayName("an owner lists their folder inside a hidden one and sees only what they own, at list")
  void anOwnerListsTheirFolderInsideAHiddenFolderAndSeesOnlyWhatTheyOwn() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %d, 0, 'Heidi''s', '%2$s', '%2$s')
        """.formatted(hidden, HEIDI));
    long heidisFolder = fixtures.idOf(ACME, "Heidi's");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %1$d, 0, 'Drafts', '%2$s', '%2$s'),
          (1, %1$d, 1, 'mine.txt', '%2$s', '%2$s'),
          (1, %1$d, 1, 'theirs.txt', 'seed', 'seed')
        """.formatted(heidisFolder, HEIDI));
    JwtMutator heidiWithoutAssign = holdingOnly(heidi(), "list", "read", "write", "delete");

    List<Node> heidisChildren = childrenOf(heidisFolder, heidiWithoutAssign);

    assertThat(heidisChildren).extracting(Node::getName).containsExactly("Drafts", "mine.txt");
    assertThat(heidisChildren).extracting(Node::getCapabilities).containsExactly(
        new Capabilities(true, false, false, false, false),
        new Capabilities(false, false, false, false, false));
    expectNotFound(hidden, heidiWithoutAssign);
  }

  @Test
  @DisplayName("a restriction on the owner's own folder never lowers its owner")
  void aRestrictionOnTheOwnersOwnFolderDoesNotLowerTheOwner() {
    fixtures.writePolicy(projects, "{}", 0);

    assertThat(topLevelFolders(alice())).extracting(Node::getName).containsExactly("Projects");
    assertThat(childrenOf(projects, alice())).extracting(Node::getName).containsExactly("Plans", "notes.txt");
    expectNotFound(projects, heidi());
  }

  @Test
  void theOwnerHoldingTheAssignRoleMaySetPoliciesOnTheirFolderAndWhatIsInIt() {
    Capabilities ownersFolder = topLevelFolders(alice()).getFirst().getCapabilities();
    Capabilities withoutTheAssignRole =
        topLevelFolders(holdingOnly(alice(), "list", "read", "write", "delete")).getFirst().getCapabilities();

    assertThat(ownersFolder.getAssign()).isTrue();
    assertThat(childrenOf(projects, alice())).allMatch(child -> child.getCapabilities().getAssign());
    assertThat(withoutTheAssignRole.getAssign()).isFalse();
  }

  @Test
  void anotherCompanysFolderIsNotFoundAndNotListed() {
    expectNotFound(globexFolder, heidi());
    assertThat(topLevelFolders(heidi())).extracting(Node::getName).doesNotContain("Globex");
  }

  @Test
  void aFileATrashedFolderAnAbsentIdAndTheRootAreNotFoundAlike() {
    for (long itemId : List.of(notes, trashed, 9_999L, fixtures.rootOf(ACME))) {
      expectNotFound(itemId, heidi());
    }
  }

  @Test
  @DisplayName("a live folder anywhere under a trashed one is not found, not even by its owner")
  void aLiveFolderAnywhereUnderATrashedOneIsNotFoundNotEvenByItsOwner() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %d, 0, 'Inside', '%2$s', '%2$s')
        """.formatted(trashed, HEIDI));
    long insideTheTrash = fixtures.idOf(ACME, "Inside");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %d, 0, 'Deeper', '%2$s', '%2$s')
        """.formatted(insideTheTrash, HEIDI));
    long belowTheTrash = fixtures.idOf(ACME, "Deeper");

    expectNotFound(insideTheTrash, heidi());
    expectNotFound(belowTheTrash, heidi());
  }

  @Test
  void aRealmRoleAddsNothingToTheListRole() {
    JwtMutator heidiWithRealmRole = mockJwt().jwt(token -> token
        .subject(HEIDI)
        .claim("organization", organizationClaimFor(ACME))
        .claim("realm_access", Map.of("roles", List.of("realm-manager"))));
    JwtMutator realmRoleHolder = holdingOnly(heidiWithRealmRole, "list");

    expectNotFound(hidden, realmRoleHolder);
    assertThat(topLevelFolders(realmRoleHolder)).extracting(Node::getName).containsExactly("Projects");
  }

  @Test
  void aTopLevelFolderIsSentWithoutAParentIdMember() {
    String topLevelBody = client.mutateWith(heidi()).get().uri(TOP_LEVEL).exchange()
        .expectStatus().isOk()
        .expectBody(String.class)
        .returnResult().getResponseBody();

    assertThat(topLevelBody).contains("\"name\":\"Projects\"").doesNotContain("parentId");
    client.mutateWith(heidi()).get().uri(childrenPath(projects)).exchange()
        .expectStatus().isOk()
        .expectBody()
        .jsonPath("$.items[0].parentId").isEqualTo(String.valueOf(projects));
  }

  @Test
  @DisplayName("each listed item carries exactly its own permission row, read for the same caller")
  void theListingAgreesWithEachItemsPermissionRow() {
    fixtures.writePolicy(projects, "{}", 2);
    fixtures.writePolicy(plans, "{}", 1);
    fixtures.writePolicy(notes, attributesOf(HEIDI), 3);

    List<Node> children = childrenOf(projects, heidi());
    CallerSettings heidisSettings = new CallerSettings(HEIDI, 1, attributesOf(HEIDI), 5, false);

    assertThat(children).hasSize(2);
    for (Node child : children) {
      long childId = WireIdentifiers.storedIdOf(child.getId());
      String permissionRowQuery = """
          select can_list, can_read, can_write, can_delete, can_assign from acl.node_permission
          where node_id = %d
          """.formatted(childId);

      Capabilities ownRow = callers.readAs(heidisSettings, permissionRowQuery, FolderListingIT::capabilitiesOf)
          .single()
          .block();

      assertThat(child.getCapabilities()).as("capabilities of %s", child.getName()).isEqualTo(ownRow);
    }
  }

  @Test
  @DisplayName("every statement on the permission view joins it on the item's id, parent and company")
  void everyStatementOnThePermissionViewJoinsOnIdParentAndCompany() {
    topLevelFolders(heidi());

    try (StatementLog statementLog = StatementLog.open()) {
      topLevelFolders(heidi());
      childrenOf(projects, heidi());

      assertThat(statementLog.selectsOn("node_permission"))
          .isNotEmpty()
          .allMatch(statement -> statement.contains("\"nodepermission\".\"node_id\" = \"node\".\"node_id\""))
          .allMatch(statement -> statement.contains("\"nodepermission\".\"parent_id\" = \"node\".\"parent_id\""))
          .allMatch(statement -> statement.contains("\"nodepermission\".\"company_id\" = \"node\".\"company_id\""));
    }
  }

  @Test
  void aListingRunsItsStatementsInOneReadOnlyTransaction() {
    topLevelFolders(heidi());

    try (StatementLog statementLog = StatementLog.open()) {
      childrenOf(projects, heidi());

      assertThat(statementLog.onlyTransactionBegunBy("BEGIN READ ONLY"))
          .anyMatch(statement -> statement.contains("node_permission"))
          .noneMatch(statement -> statement.contains("access_grant"));
    }
  }

  @Test
  @DisplayName("slice: a page costs two statements, the folder's own check or the root's lookup and the page; no count")
  void aPageCostsTwoStatementsAndNoCount() {
    topLevelFolders(heidi());

    try (StatementLog statementLog = StatementLog.open()) {
      childrenOf(projects, heidi());

      assertThat(statementLog.selectsOn("node")).hasSize(2).noneMatch(statement -> statement.toLowerCase(Locale.ROOT).contains("count("));
    }

    try (StatementLog statementLog = StatementLog.open()) {
      topLevelFolders(heidi());

      assertThat(statementLog.selectsOn("node")).hasSize(2).noneMatch(statement -> statement.toLowerCase(Locale.ROOT).contains("count("));
    }
  }

  @Test
  @DisplayName("preview log: a listing logs a redacted preview of each typed query, in the order it runs")
  void aListingLogsARedactedPreviewOfEachTypedQueryInTheOrderItRuns() {
    topLevelFolders(heidi());

    try (StatementLog statementLog = StatementLog.open();
        QueryPreviewLog previewLog = QueryPreviewLog.open()) {
      childrenOf(projects, heidi());

      List<String> executedSelects = statementLog.selects();
      List<QueryPreview> previews = previewLog.previews();

      assertThat(previews).hasSameSizeAs(executedSelects);

      for (int index = 0; index < previews.size(); index++) {
        QueryPreview preview = previews.get(index);

        assertThat(executedSelects.get(index)).startsWith(preview.statement());
        assertThat(preview.bindingLines()).hasSize(preview.markerCount());
        assertThat(preview.bindingLinesShowingAValue()).isEmpty();
      }
    }
  }

  @Test
  @DisplayName("an item never changed shows its creator as its modifier, at its creation time")
  void anItemNeverChangedShowsItsCreatorAsItsModifierAtItsCreationTime() {
    Node projectsFolder = topLevelFolders(heidi()).getFirst();

    assertThat(projectsFolder.getCreatedBy()).isEqualTo(new Actor(ALICE));
    assertThat(projectsFolder.getModifiedBy()).isEqualTo(projectsFolder.getCreatedBy());
    assertThat(projectsFolder.getModifiedAt()).isEqualTo(projectsFolder.getCreatedAt());
  }

  @Test
  @DisplayName("creator and modifier are each named from the user's row, and unnamed without one")
  void creatorAndModifierAreEachNamedFromTheUsersRowAndUnnamedWithoutOne() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner, modified_by, modified_at)
        values (1, %d, 1, 'edited.txt', 'seed', 'seed', '%s', now() + interval '1 minute')
        """.formatted(projects, HEIDI));
    JwtMutator namedHeidi = TestCallers.namedMemberOf(ACME, HEIDI, HEIDI_NAME);

    Node editedFile = childNamed(childrenOf(projects, namedHeidi), "edited.txt");

    assertThat(editedFile.getCreatedBy()).isEqualTo(new Actor("seed"));
    assertThat(editedFile.getModifiedBy()).isEqualTo(new Actor(HEIDI).displayName(HEIDI_NAME));
    assertThat(editedFile.getModifiedAt()).isAfter(editedFile.getCreatedAt());
  }

  @Test
  @DisplayName("a user's name is not shown on another company's items")
  void aUsersNameIsNotShownOnAnotherCompanysItems() {
    fixtures.run("""
        insert into app_user (company_id, sub, username, display_name)
        select company_id, 'seed', 'seed', 'Seed of Globex' from company where alias = 'globex'
        """);

    Node notesFile = childNamed(childrenOf(projects, heidi()), "notes.txt");

    assertThat(notesFile.getCreatedBy()).isEqualTo(new Actor("seed"));
  }

  @Test
  @DisplayName("a user of two companies keeps their name in one after changing it in the other")
  void aUserOfTwoCompaniesKeepsTheirNameInOneAfterChangingItInTheOther() {
    fixtures.run("update node set created_by = '%1$s', owner = '%1$s' where node_id = %2$d".formatted(HEIDI, notes));
    topLevelFolders(TestCallers.namedMemberOf(ACME, HEIDI, HEIDI_NAME));

    topLevelFolders(TestCallers.namedMemberOf(GLOBEX, HEIDI, HEIDI_NAME));
    topLevelFolders(TestCallers.namedMemberOf(GLOBEX, HEIDI, "Heidi of Globex"));

    Node notesFile = childNamed(childrenOf(projects, alice()), "notes.txt");
    assertThat(notesFile.getCreatedBy()).isEqualTo(new Actor(HEIDI).displayName(HEIDI_NAME));
  }

  private static Node childNamed(List<Node> children, String name) {
    for (Node child : children) {
      if (child.getName().equals(name)) {
        return child;
      }
    }

    throw new AssertionError("no child named " + name);
  }

  private static Capabilities capabilitiesOf(Readable row) {
    return new Capabilities(
        row.get("can_list", Boolean.class),
        row.get("can_read", Boolean.class),
        row.get("can_write", Boolean.class),
        row.get("can_delete", Boolean.class),
        row.get("can_assign", Boolean.class));
  }

  private List<Node> childrenOf(long folderId, JwtMutator caller) {
    return pageAt(client, childrenPath(folderId), caller).getItems();
  }

  private List<Node> topLevelFolders(JwtMutator caller) {
    return pageAt(client, TOP_LEVEL, caller).getItems();
  }

  private void expectNotFound(long folderId, JwtMutator caller) {
    ListingRequests.expectProblem(
        client, childrenPath(folderId), caller, HttpStatus.NOT_FOUND, ProblemTypes.ITEM_NOT_FOUND);
  }
}

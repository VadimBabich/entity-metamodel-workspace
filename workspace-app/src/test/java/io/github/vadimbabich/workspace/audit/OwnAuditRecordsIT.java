package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.ListingRequests.AUDIT_RECORDS;
import static io.github.vadimbabich.workspace.support.ListingRequests.COMPANY_STORAGE_LIMIT;
import static io.github.vadimbabich.workspace.support.ListingRequests.MERGE_PATCH;
import static io.github.vadimbabich.workspace.support.ListingRequests.OWN_AUDIT_RECORDS;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STATUS_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STORAGE_LIMIT_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.policiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.userStatusChange;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.API_ROLES;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.namedMemberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.AuditAction;
import io.github.vadimbabich.workspace.contract.model.AuditRecord;
import io.github.vadimbabich.workspace.contract.model.AuditRecordPage;
import io.github.vadimbabich.workspace.contract.model.AuditSubjectKind;
import io.github.vadimbabich.workspace.contract.model.ChangedColumn;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("A user's own audit records")
class OwnAuditRecordsIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;

  @BeforeEach
  void seedAFolderWithAFileAndNoRecords() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.txt')");
    report = fixtures.idOf(ACME, "report.txt");
    fixtures.forgetRecordedChanges();
  }

  @Test
  void withoutATokenNothingIsRead() {
    expectProblem(
        client.get().uri(OWN_AUDIT_RECORDS).exchange(), HttpStatus.UNAUTHORIZED,
        ProblemTypes.BASE + "unauthenticated");
  }

  @Test
  @DisplayName("who renamed a file finds the record with both names, and another user does not")
  void aUserFindsTheirRenameAndAnotherUserDoesNot() {
    rename(report, "plan.txt", alice());

    AuditRecord renaming = ownRecordsOf(alice()).getFirst();

    assertThat(renaming.getActor().getSubject()).isEqualTo(ALICE);
    assertThat(renaming.getItemId()).isEqualTo(wireIdOf(report));
    assertThat(renaming.getAction()).isEqualTo(AuditAction.UPDATE);
    assertThat(renaming.getChanges()).singleElement().satisfies(name -> {
      assertThat(name.getName()).isEqualTo("name");
      assertThat(name.getOld().get()).isEqualTo("report.txt");
      assertThat(name.getNew().get()).isEqualTo("plan.txt");
    });
    assertThat(ownRecordsOf(heidi())).isEmpty();
  }

  @Test
  @DisplayName("a purge lists the deleted policies without who had access, and a policy the caller set in full")
  void aDeletedPolicyIsListedWithoutItsContent() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Archive')");
    long archive = fixtures.idOf(ACME, "Archive");
    fixtures.writePolicy(archive, attributesOf(HEIDI), FixtureDatabase.LEVEL_READ);
    fixtures.writePolicy(archive, attributesOf(ALICE), FixtureDatabase.LEVEL_DELETE);
    fixtures.trash(archive);
    fixtures.ownedBy(report, ALICE);
    changed(HttpMethod.PUT, policiesPath(report), """
        {"policies": [{"attributes": {"subject": "sub-heidi"}, "level": "READ"}]}
        """, alice());

    client.mutateWith(alice()).delete().uri(trashedItemPath(archive)).exchange()
        .expectStatus().isNoContent();

    List<AuditRecord> ofPolicies = pageAt("?subjectKind=POLICY", alice()).getItems();

    assertThat(ofPolicies).extracting(AuditRecord::getAction)
        .containsExactly(AuditAction.DELETE, AuditAction.DELETE, AuditAction.CREATE);
    assertThat(ofPolicies.subList(0, 2)).allSatisfy(deletedPolicy -> {
      assertThat(deletedPolicy.getItemId()).isEqualTo(wireIdOf(archive));
      assertThat(deletedPolicy.getPolicyId()).isNotNull();
      assertThat(deletedPolicy.getChanges()).isEmpty();
    });
    assertThat(ofPolicies.getLast().getChanges()).extracting(ChangedColumn::getName).contains("attributes", "level");
  }

  @Test
  @DisplayName("a refusal by policy, by role and for a hidden item is recorded, and absent from one's own records")
  void aRefusedRequestIsAbsent() {
    fixtures.writePolicy(report, attributesOf(ALICE), FixtureDatabase.LEVEL_READ);
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'hidden.txt')");
    long hidden = fixtures.idOf(ACME, "hidden.txt");
    fixtures.writePolicy(hidden, attributesOf(ALICE), FixtureDatabase.LEVEL_NONE);

    renameRequest(report, "plan.txt", alice()).expectStatus().isForbidden();
    expectProblem(client, AUDIT_RECORDS, alice(), HttpStatus.FORBIDDEN, ProblemTypes.PERMISSION_DENIED);
    expectProblem(client, itemPath(hidden), alice(), HttpStatus.NOT_FOUND, ProblemTypes.ITEM_NOT_FOUND);

    assertThat(fixtures.rowsOf("audit.record where outcome = 'refused' and actor = 'sub-alice'")).isEqualTo(3);
    assertThat(ownRecordsOf(alice())).isEmpty();
  }

  @Test
  @DisplayName("an administrator finds their own actions and changes about themselves, and nobody else's action")
  void anAdministratorFindsOnlyTheirOwn() {
    rename(report, "plan.txt", alice());
    changeLimitOf(HEIDI);
    changeLimitOf(ADMINISTRATOR);

    List<AuditRecord> ownRecords = ownRecordsOf(administrator());

    assertThat(ownRecords).extracting(AuditRecord::getActor).extracting(Actor::getSubject)
        .containsExactly(ADMINISTRATOR, ADMINISTRATOR);
    assertThat(ownRecords).extracting(AuditRecord::getAffectedUser).extracting(Actor::getSubject)
        .containsExactly(ADMINISTRATOR, HEIDI);
  }

  @Test
  @DisplayName("a user finds the change of their limit and, once active again, of their status, with who made it")
  void aUserFindsWhatAnAdministratorChangedAboutThem() {
    changeLimitOf(ALICE);
    changeLimitOf(HEIDI);
    changed(HttpMethod.PUT, COMPANY_STORAGE_LIMIT, "{\"limitBytes\": 5000}", administrator());
    changed(HttpMethod.POST, USER_STATUS_CHANGES, userStatusChange(ALICE, "INACTIVE"), administrator());

    client.mutateWith(alice()).get().uri(OWN_AUDIT_RECORDS).exchange()
        .expectStatus().isUnauthorized();

    changed(HttpMethod.POST, USER_STATUS_CHANGES, userStatusChange(ALICE, "ACTIVE"), administrator());

    List<AuditRecord> changesOfAlice = ownRecordsOf(alice());

    assertThat(changesOfAlice).extracting(AuditRecord::getSubjectKind)
        .containsExactly(AuditSubjectKind.USER, AuditSubjectKind.USER, AuditSubjectKind.STORAGE_LIMIT);
    assertThat(changesOfAlice).extracting(AuditRecord::getActor)
        .containsOnly(new Actor(ADMINISTRATOR).displayName("Ada Admin"));
    assertThat(changesOfAlice).extracting(AuditRecord::getAffectedUser).extracting(Actor::getSubject)
        .containsOnly(ALICE);
  }

  @Test
  @DisplayName("page by page both kinds come once each, newest first, and only the last page has no cursor")
  void pagesNeitherSkipNorRepeatARecord() {
    rename(report, "one.txt", alice());
    changeLimitOf(ALICE);
    rename(report, "two.txt", alice());
    List<String> pagedIds = new ArrayList<>();

    AuditRecordPage page = pageAt("?limit=1", alice());
    addIdsOf(page, pagedIds);

    while (page.getNextCursor() != null) {
      page = pageAt("?limit=1&cursor=" + page.getNextCursor(), alice());
      addIdsOf(page, pagedIds);
    }

    List<String> idsOnOnePage = new ArrayList<>();
    addIdsOf(pageAt("", alice()), idsOnOnePage);

    assertThat(pagedIds).hasSize(3).isEqualTo(idsOnOnePage);
  }

  @Test
  @DisplayName("a filter by item and by period holds, and an id that names no item gives an empty page")
  void theFiltersHold() {
    rename(report, "one.txt", alice());
    rename(projects, "Plans", alice());

    assertThat(pageAt("?itemId=" + wireIdOf(report), alice()).getItems()).singleElement()
        .extracting(AuditRecord::getItemId).isEqualTo(wireIdOf(report));
    assertThat(pageAt("?itemId=999999", alice()).getItems()).isEmpty();
    assertThat(pageAt("?recordedFrom=2099-01-01T00:00:00Z", alice()).getItems()).isEmpty();
    assertThat(pageAt("?recordedBefore=2020-01-01T00:00:00Z", alice()).getItems()).isEmpty();
  }

  @Test
  void aCursorOfTheOtherOperationIsRefused() {
    rename(report, "one.txt", administrator());
    rename(report, "two.txt", administrator());
    String ownCursor = pageAt("?limit=1", administrator()).getNextCursor();
    String companyCursor =
        bodyAt(client, AUDIT_RECORDS + "?limit=1", administrator(), AuditRecordPage.class).getNextCursor();

    expectRefusal(client, AUDIT_RECORDS + "?cursor=" + ownCursor, administrator(),
        ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(client, OWN_AUDIT_RECORDS + "?cursor=" + companyCursor, administrator(),
        ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "?actor=sub-alice", "?outcome=REFUSED", "?order=NEWEST_FIRST", "?action=TRUNCATE", "?itemId=a%20b"})
  @DisplayName("a parameter or a value the operation does not have is refused")
  void whatTheContractDoesNotHaveIsRefused(String query) {
    client.mutateWith(alice()).get().uri(URI.create(OWN_AUDIT_RECORDS + query)).exchange()
        .expectStatus().isBadRequest()
        .expectBody().jsonPath("$.type").isEqualTo(ProblemTypes.INVALID_REQUEST);
  }

  @Test
  @DisplayName("reading one's own records leaves no record, in one transaction that only reads")
  void readingLeavesNoRecord() {
    rename(report, "plan.txt", alice());

    try (StatementLog statementLog = StatementLog.open()) {
      assertThat(ownRecordsOf(alice())).hasSize(1);
      assertThat(statementLog.onlyTransactionBegunBy("BEGIN READ ONLY"))
          .filteredOn(statement -> statement.contains("record_id"))
          .hasSize(2);
    }

    assertThat(fixtures.rowsOf("audit.record")).isEqualTo(1);
  }

  private void changeLimitOf(String subject) {
    changed(HttpMethod.POST, USER_STORAGE_LIMIT_CHANGES,
        "{\"subject\": \"%s\", \"limitBytes\": 1000}".formatted(subject), administrator());
  }

  private void changed(HttpMethod method, String path, String body, JwtMutator caller) {
    client.mutateWith(caller).method(method).uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange()
        .expectStatus().isOk();
  }

  private void rename(long itemId, String name, JwtMutator caller) {
    renameRequest(itemId, name, caller).expectStatus().isOk();
  }

  private WebTestClient.ResponseSpec renameRequest(long itemId, String name, JwtMutator caller) {
    return client.mutateWith(caller).patch().uri(itemPath(itemId))
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("name", name))
        .exchange();
  }

  private List<AuditRecord> ownRecordsOf(JwtMutator caller) {
    return pageAt("", caller).getItems();
  }

  private AuditRecordPage pageAt(String query, JwtMutator caller) {
    return bodyAt(client, OWN_AUDIT_RECORDS + query, caller, AuditRecordPage.class);
  }

  private static void addIdsOf(AuditRecordPage page, List<String> collectedIds) {
    for (AuditRecord auditRecord : page.getItems()) {
      collectedIds.add(auditRecord.getId());
    }
  }

  /** Holds the API's roles beside the administrator's: without the first the operation is refused. */
  private static JwtMutator administrator() {
    List<String> everyRole = new ArrayList<>(API_ROLES);
    everyRole.add(ADMINISTRATOR_ROLE);

    return holdingOnly(namedMemberOf(ACME, ADMINISTRATOR, "Ada Admin"), everyRole.toArray(String[]::new));
  }
}

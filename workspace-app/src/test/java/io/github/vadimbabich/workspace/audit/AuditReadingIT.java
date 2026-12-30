package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.ListingRequests.AUDIT_RECORDS;
import static io.github.vadimbabich.workspace.support.ListingRequests.COMPANY_STORAGE_LIMIT;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STATUS_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STORAGE_LIMIT_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.userStatusChange;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.API_ROLES;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeAdministrator;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static io.github.vadimbabich.workspace.support.TestCallers.namedMemberOf;
import static io.github.vadimbabich.workspace.support.TestDatabase.APPLICATION_ROLE;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.AuditAction;
import io.github.vadimbabich.workspace.contract.model.AuditOutcome;
import io.github.vadimbabich.workspace.contract.model.AuditRecord;
import io.github.vadimbabich.workspace.contract.model.AuditRecordPage;
import io.github.vadimbabich.workspace.contract.model.AuditSubjectKind;
import io.github.vadimbabich.workspace.support.ClientTrace;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Reading the audit trail")
class AuditReadingIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;
  private static final String BY_TRANSACTION = "?order=TRANSACTION_NUMBER";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;

  @BeforeEach
  void seedTwoCompaniesWithoutRecords() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertGlobex();
    fixtures.forgetRecordedChanges();
  }

  @Test
  void withoutATokenTheTrailIsNotRead() {
    expectProblem(
        client.get().uri(AUDIT_RECORDS).exchange(), HttpStatus.UNAUTHORIZED, ProblemTypes.BASE + "unauthenticated");

    assertThat(recordedReads()).isEmpty();
  }

  @Test
  @DisplayName("every role of the API together does not open the trail, and the refused request reads nothing")
  void theRolesOfTheApiDoNotOpenTheTrail() {
    expectProblem(client, AUDIT_RECORDS, holdingOnly(alice(), API_ROLES.toArray(String[]::new)), HttpStatus.FORBIDDEN,
        ProblemTypes.PERMISSION_DENIED);

    assertThat(recordedReads()).isEmpty();
  }

  @Test
  @DisplayName("a created folder is listed with its caller by name, its request, its item and the columns it was given")
  void aChangeIsListedWithWhoDidWhatToWhich() {
    client.mutateWith(namedMemberOf(ACME, ALICE, "Alice Example")).post().uri(childrenPath(projects))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .bodyValue(Map.of("name", "Drafts"))
        .exchange()
        .expectStatus().isCreated();
    long drafts = fixtures.idOf(ACME, "Drafts");

    AuditRecord creation = recordsAt("").getFirst();

    assertThat(creation.getActor()).isEqualTo(new Actor(ALICE).displayName("Alice Example"));
    assertThat(creation.getRequestId()).isEqualTo(ClientTrace.TRACE_ID);
    assertThat(creation.getSubjectKind()).isEqualTo(AuditSubjectKind.ITEM);
    assertThat(creation.getAction()).isEqualTo(AuditAction.CREATE);
    assertThat(creation.getOutcome()).isEqualTo(AuditOutcome.SUCCEEDED);
    assertThat(creation.getItemId()).isEqualTo(wireIdOf(drafts));
    assertThat(creation.getPolicyId()).isNull();
    assertThat(creation.getProblemCode()).isNull();
    assertThat(creation.getDetails()).isEmpty();
    assertThat(creation.getChanges())
        .anySatisfy(name -> {
          assertThat(name.getName()).isEqualTo("name");
          assertThat(name.getOld().isPresent()).isFalse();
          assertThat(name.getNew().get()).isEqualTo("Drafts");
        })
        .anySatisfy(parent -> {
          assertThat(parent.getName()).isEqualTo("parent_id");
          assertThat(parent.getNew().get()).isEqualTo(wireIdOf(projects));
        });
  }

  @Test
  @DisplayName("a policy's record names the policy, and an actor the company does not know is named by subject alone")
  void aPolicysRecordNamesThePolicyAndAnUnknownActorBySubject() {
    fixtures.writePolicy(projects, attributesOf(HEIDI), 2);
    long policyId = fixtures.longSelectedBy(
        "select access_policy_id from acl.access_policy where node_id = %d and attributes ->> 'sub' = 'sub-heidi'"
            .formatted(projects), Map.of());
    fixtures.run("update audit.record set actor = 'sub-unknown'");

    AuditRecord policyCreation = recordsAt("?subjectKind=POLICY").getFirst();

    assertThat(policyCreation.getPolicyId()).isEqualTo(wireIdOf(policyId));
    assertThat(policyCreation.getItemId()).isEqualTo(wireIdOf(projects));
    assertThat(policyCreation.getActor()).isEqualTo(new Actor("sub-unknown"));
  }

  @Test
  @DisplayName("a user's limit and status are listed with the user they affect, the company's limit with none")
  void aChangeOfAUserIsListedWithTheAffectedUser() {
    fixtures.run("""
        insert into app_user (company_id, sub, username, display_name)
        values (1, 'sub-heidi', 'heidi', 'Heidi of Acme'), (2, 'sub-unknown', 'unknown', 'Known to Globex alone')
        """);
    changeAsAdministrator(HttpMethod.PUT, COMPANY_STORAGE_LIMIT, "{\"limitBytes\": 5000}");
    changeAsAdministrator(HttpMethod.POST, USER_STORAGE_LIMIT_CHANGES, """
        {"subject": "sub-unknown", "limitBytes": 1000}
        """);
    changeAsAdministrator(HttpMethod.POST, USER_STATUS_CHANGES, userStatusChange(HEIDI, "INACTIVE"));

    List<AuditRecord> limitChanges = recordsAt("?subjectKind=STORAGE_LIMIT");
    AuditRecord statusChange = recordsAt("?subjectKind=USER").getFirst();

    assertThat(limitChanges).extracting(AuditRecord::getSubjectKind).containsOnly(AuditSubjectKind.STORAGE_LIMIT);
    assertThat(limitChanges).extracting(AuditRecord::getAction).containsOnly(AuditAction.UPDATE);
    assertThat(limitChanges).extracting(AuditRecord::getAffectedUser)
        .containsExactly(new Actor("sub-unknown"), null);
    assertThat(statusChange.getAffectedUser()).isEqualTo(new Actor(HEIDI).displayName("Heidi of Acme"));
    assertThat(statusChange.getActor().getSubject()).isEqualTo(ADMINISTRATOR);
    assertThat(statusChange.getChanges()).singleElement().satisfies(inactive -> {
      assertThat(inactive.getName()).isEqualTo("inactive");
      assertThat(inactive.getOld().get()).isEqualTo(false);
      assertThat(inactive.getNew().get()).isEqualTo(true);
    });
    assertThat(recordsAt("?subjectKind=AUDIT")).last().extracting(AuditRecord::getDetails)
        .isEqualTo(Map.of("order", "NEWEST_FIRST", "subjectKind", "STORAGE_LIMIT"));
  }

  @Test
  @DisplayName("what a record has no value for is left out of the JSON, and a value that did not exist as well")
  void anAbsentValueIsLeftOut() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Drafts')");

    client.mutateWith(acmeAdministrator()).get().uri(AUDIT_RECORDS).exchange()
        .expectStatus().isOk()
        .expectBody()
        .jsonPath("$.items[0].problemCode").doesNotExist()
        .jsonPath("$.items[0].policyId").doesNotExist()
        .jsonPath("$.items[0].affectedUser").doesNotExist()
        .jsonPath("$.items[0].actor.displayName").doesNotExist()
        .jsonPath("$.items[0].changes[?(@.name == 'name')].new").isEqualTo("Drafts")
        .jsonPath("$.items[0].changes[?(@.name == 'name')].old").doesNotExist()
        .jsonPath("$.items[0].details").isEmpty()
        .jsonPath("$.nextCursor").doesNotExist();
  }

  @Test
  @DisplayName("page by page every record comes once, newest first, though each page read adds a record")
  void pagesNeitherSkipNorRepeatARecord() {
    fixtures.insertChildren(
        projects, "kind_rank, name", "(0, 'one'), (0, 'two'), (0, 'three'), (0, 'four'), (0, 'five')");
    List<Long> recordIds = recordIdsNewestFirst();
    List<String> pagedIds = new ArrayList<>();

    AuditRecordPage page = pageAt("?limit=2");
    addIdsOf(page, pagedIds);

    while (page.getNextCursor() != null) {
      page = pageAt("?limit=2&cursor=" + page.getNextCursor());
      addIdsOf(page, pagedIds);
    }

    assertThat(pagedIds)
        .hasSize(5)
        .containsExactlyElementsOf(recordIds.stream().map(String::valueOf).toList());
    assertThat(recordedReads()).hasSize(3);
  }

  @Test
  @DisplayName("a program that read to the end gets a later change with the cursor it kept, and no record twice")
  void aProgramGoesOnWhereItStopped() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'one'), (0, 'two'), (0, 'three')");
    List<Long> recordsBefore = recordIdsNewestFirst().reversed();
    List<String> copiedIds = new ArrayList<>();

    AuditRecordPage page = pageByTransactionAt("&limit=2");
    addIdsOf(page, copiedIds);

    while (page.getItems().size() == 2) {
      page = pageByTransactionAt("&limit=2&cursor=" + page.getNextCursor());
      addIdsOf(page, copiedIds);
    }

    assertThat(copiedIds).startsWith(recordsBefore.stream().map(String::valueOf).toArray(String[]::new));

    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'four')");
    AuditRecordPage later = pageByTransactionAt("&cursor=" + page.getNextCursor());
    addIdsOf(later, copiedIds);

    assertThat(later.getItems()).last().extracting(AuditRecord::getAction).isEqualTo(AuditAction.CREATE);
    assertThat(copiedIds).doesNotHaveDuplicates();
    assertThat(later.getItems()).first().extracting(AuditRecord::getDetails)
        .isEqualTo(Map.of("order", "TRANSACTION_NUMBER"));
  }

  @Test
  @DisplayName("an empty first page, held back by an open change, carries a cursor that returns all after the commit")
  void anEmptyFirstPageCarriesACursorThatLosesNoRecord() {
    Connection openChange = Objects.requireNonNull(fixtures.openConnection().block());
    String cursorOfTheEmptyFirstPage;

    try {
      Mono.from(openChange.beginTransaction()).block();
      FixtureDatabase.execute(openChange, FixtureDatabase.fileByAnother(projects, "late.txt")).block();
      fixtures.insertChildren(projects, "kind_rank, name", "(0, 'early')");

      AuditRecordPage emptyFirstPage = pageAt(BY_TRANSACTION);
      cursorOfTheEmptyFirstPage = emptyFirstPage.getNextCursor();

      assertThat(emptyFirstPage.getItems()).isEmpty();
      assertThat(cursorOfTheEmptyFirstPage).isNotNull();

      Mono.from(openChange.commitTransaction()).block();
    } finally {
      FixtureDatabase.close(openChange).block();
    }

    AuditRecordPage afterTheCommit = pageByTransactionAt("&cursor=" + cursorOfTheEmptyFirstPage);

    assertThat(afterTheCommit.getItems()).extracting(AuditRecord::getSubjectKind)
        .containsExactly(AuditSubjectKind.ITEM, AuditSubjectKind.ITEM, AuditSubjectKind.AUDIT);
  }

  @Test
  @DisplayName("an empty page after a record that was read continues after that record")
  void anEmptyLaterPageContinuesWhereItsRequestStarted() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'first')");
    Connection openChange = Objects.requireNonNull(fixtures.openConnection().block());

    fixtures.awaitThatNoOpenTransactionHoldsRecordsBack();

    try {
      Mono.from(openChange.beginTransaction()).block();
      FixtureDatabase.execute(openChange, FixtureDatabase.fileByAnother(projects, "late.txt")).block();

      AuditRecordPage firstPage = pageAt(BY_TRANSACTION);
      String cursorAfterTheFirst = firstPage.getNextCursor();
      AuditRecordPage heldBack = pageAt(BY_TRANSACTION + "&cursor=" + cursorAfterTheFirst);

      assertThat(firstPage.getItems()).hasSize(1);
      assertThat(heldBack.getItems()).isEmpty();
      assertThat(heldBack.getNextCursor()).isEqualTo(cursorAfterTheFirst);
    } finally {
      FixtureDatabase.close(openChange).block();
    }
  }

  @Test
  void aCursorOfOneOrderIsRefusedInTheOther() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'one'), (0, 'two')");
    String newestFirst = pageAt("?limit=1").getNextCursor();
    String byTransaction = pageByTransactionAt("&limit=1").getNextCursor();

    expectRefusal(client, AUDIT_RECORDS + BY_TRANSACTION + "&cursor=" + newestFirst, acmeAdministrator(),
        ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(client, AUDIT_RECORDS + "?cursor=" + byTransaction, acmeAdministrator(),
        ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  @DisplayName("each page read leaves one record with its order and filters, which that page does not hold")
  void aPageReadIsRecordedWithItsFiltersAndIsAbsentFromThatPage() {
    AuditRecordPage page = pageAt("?itemId=%s&actor=sub-alice&subjectKind=ITEM&action=CREATE&outcome=SUCCEEDED"
        .formatted(wireIdOf(projects)) + "&recordedFrom=2026-01-01T00:00:00Z&recordedBefore=2099-01-01T00:00:00Z");

    assertThat(page.getItems()).isEmpty();
    assertThat(recordedReads()).containsExactly(ADMINISTRATOR);

    AuditRecord read = recordsAt("?subjectKind=AUDIT").getFirst();

    assertThat(read.getAction()).isEqualTo(AuditAction.READ);
    assertThat(read.getActor().getSubject()).isEqualTo(ADMINISTRATOR);
    assertThat(read.getItemId()).isNull();
    assertThat(read.getChanges()).isEmpty();
    assertThat(read.getDetails()).isEqualTo(Map.of(
        "order", "NEWEST_FIRST",
        "itemId", wireIdOf(projects),
        "actor", ALICE,
        "subjectKind", "ITEM",
        "action", "CREATE",
        "outcome", "SUCCEEDED",
        "recordedFrom", "2026-01-01T00:00:00Z",
        "recordedBefore", "2099-01-01T00:00:00Z"));
  }

  @Test
  void eachAdministratorReadsTheRecordsOfTheirOwnCompanyOnly() {
    fixtures.writePolicy(projects, attributesOf(HEIDI), 2);
    fixtures.writeDefaultPolicy(GLOBEX);

    AuditRecordPage globexPage = bodyAt(client, AUDIT_RECORDS,
        holdingOnly(memberOf(GLOBEX, ADMINISTRATOR), ADMINISTRATOR_ROLE), AuditRecordPage.class);

    assertThat(recordIdsOf(globexPage)).containsExactlyElementsOf(policyRecordIdsOf(GLOBEX_ID));
    assertThat(recordIdsOf(pageAt(""))).containsExactlyElementsOf(policyRecordIdsOf(ACME_ID));
  }

  @ParameterizedTest
  @ValueSource(strings = {"999999", "007", "not-an-item", "99999999999999999999"})
  @DisplayName("an id that names no item gives an empty page, and the read is recorded with the id as it was given")
  void anIdThatNamesNoItemGivesAnEmptyPage(String wireId) {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Drafts')");

    assertThat(recordsAt("?itemId=" + wireId)).isEmpty();
    assertThat(recordsAt("?subjectKind=AUDIT").getFirst().getDetails()).containsEntry("itemId", wireId);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "?path=/Projects", "?action=TRUNCATE", "?subjectKind=item", "?recordedFrom=%2B300000-01-01T00:00:00Z",
      "?order=OLDEST_FIRST", "?itemId=a%20b", "?actor="})
  @DisplayName("a parameter or a value the contract does not have is refused")
  void whatTheContractDoesNotHaveIsRefused(String query) {
    client.mutateWith(acmeAdministrator()).get().uri(URI.create(AUDIT_RECORDS + query)).exchange()
        .expectStatus().isBadRequest()
        .expectBody().jsonPath("$.type").isEqualTo(ProblemTypes.INVALID_REQUEST);

    assertThat(recordedReads()).isEmpty();
  }

  @Test
  void aCursorOfAnotherFilterIsRefusedAndNothingIsRead() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'one'), (0, 'two')");
    String cursor = pageAt("?limit=1").getNextCursor();

    expectRefusal(client, AUDIT_RECORDS + "?action=CREATE&cursor=" + cursor, acmeAdministrator(),
        ProblemTypes.CURSOR_OF_ANOTHER_QUERY);

    assertThat(recordedReads()).hasSize(1);
  }

  @Test
  @DisplayName("a page whose reading cannot be recorded is not given out")
  void withoutTheRecordOfTheReadThereIsNoPage() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Secret plans')");
    fixtures.run("revoke execute on function audit.record_read(jsonb) from " + APPLICATION_ROLE);

    try {
      client.mutateWith(acmeAdministrator()).get().uri(AUDIT_RECORDS).exchange()
          .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
          .expectBody(String.class)
          .value(answer -> assertThat(answer).doesNotContain("Secret plans").doesNotContain("items"));
    } finally {
      fixtures.run("grant execute on function audit.record_read(jsonb) to " + APPLICATION_ROLE);
    }

    assertThat(recordedReads()).isEmpty();
  }

  private void changeAsAdministrator(HttpMethod method, String path, String body) {
    client.mutateWith(acmeAdministrator()).method(method).uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange()
        .expectStatus().isOk();
  }

  private AuditRecordPage pageAt(String query) {
    return bodyAt(client, AUDIT_RECORDS + query, acmeAdministrator(), AuditRecordPage.class);
  }

  private AuditRecordPage pageByTransactionAt(String furtherParameters) {
    fixtures.awaitThatNoOpenTransactionHoldsRecordsBack();

    return pageAt(BY_TRANSACTION + furtherParameters);
  }

  private List<AuditRecord> recordsAt(String query) {
    return pageAt(query).getItems();
  }

  private static void addIdsOf(AuditRecordPage page, List<String> collectedIds) {
    for (AuditRecord auditRecord : page.getItems()) {
      collectedIds.add(auditRecord.getId());
    }
  }

  private static List<Long> recordIdsOf(AuditRecordPage page) {
    List<Long> recordIds = new ArrayList<>();

    for (AuditRecord auditRecord : page.getItems()) {
      recordIds.add(Long.valueOf(auditRecord.getId()));
    }

    return recordIds;
  }

  private List<Long> recordIdsNewestFirst() {
    return idsSelectedBy("select record_id from audit.record order by recorded_at desc, record_id desc");
  }

  private List<Long> policyRecordIdsOf(long companyId) {
    return idsSelectedBy("""
        select record_id from audit.record where company_id = %d and subject = 'policy'
        order by recorded_at desc, record_id desc
        """.formatted(companyId));
  }

  private List<Long> idsSelectedBy(String query) {
    List<Long> recordIds = new ArrayList<>();

    StepVerifier.create(fixtures.sql(query).map(row -> Objects.requireNonNull(row.get(0, Long.class))).all())
        .recordWith(() -> recordIds)
        .thenConsumeWhile(_ -> true)
        .verifyComplete();

    return recordIds;
  }

  private List<String> recordedReads() {
    List<String> readers = new ArrayList<>();

    StepVerifier.create(fixtures.sql("select actor from audit.record where subject = 'audit' and action = 'read'")
            .map(row -> Objects.requireNonNull(row.get(0, String.class))).all())
        .recordWith(() -> readers)
        .thenConsumeWhile(_ -> true)
        .verifyComplete();

    return readers;
  }
}

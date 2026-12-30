package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.ListingRequests.MERGE_PATCH;
import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.operationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.restorationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.thumbnailPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingNoRole;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static io.github.vadimbabich.workspace.support.TestCallers.withoutOrganization;
import static io.github.vadimbabich.workspace.support.TestDatabase.APPLICATION_ROLE;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.support.ClientTrace;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.RecordedRefusal;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Audit records of refused requests")
class RefusalsIT {

  private static final long ACME_ID = 1;
  private static final long MISSING_ITEM = 999_999;
  private static final byte[] NOTES = "Meeting at noon".getBytes(StandardCharsets.UTF_8);
  private static final String FOUND_NOTHING = "item-not-found";
  private static final String DENIED = "permission-denied";
  private static final String QUOTA = "quota-exceeded";
  private static final String FUNCTION =
      "function audit.record_refusal(text, text, bigint, boolean, jsonb, text, text, text)";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long archive;
  private long hidden;
  private long trashed;
  private long hiddenInTheTrash;
  private long trashedBelowATrashedFolder;

  @BeforeEach
  void seedVisibleHiddenAndTrashedItems() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (1, 'report.txt'), (0, 'Archive'), (0, 'Hidden'), (0, 'Trashed'), (0, 'Hidden in the trash'),
        (0, 'Trashed folder')
        """);
    report = fixtures.idOf(ACME, "report.txt");
    archive = fixtures.idOf(ACME, "Archive");
    hidden = fixtures.idOf(ACME, "Hidden");
    trashed = fixtures.idOf(ACME, "Trashed");
    hiddenInTheTrash = fixtures.idOf(ACME, "Hidden in the trash");
    long trashedFolder = fixtures.idOf(ACME, "Trashed folder");
    fixtures.insertChildren(trashedFolder, "kind_rank, name", "(1, 'Below')");
    trashedBelowATrashedFolder = fixtures.idOf(ACME, "Below");

    fixtures.writeVersion(report, "acme/report/1", 100, "2026-12-01T10:00:00Z");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.writePolicy(hiddenInTheTrash, EVERYONE, LEVEL_NONE);
    fixtures.trash(trashed);
    fixtures.trash(hiddenInTheTrash);
    fixtures.trash(trashedBelowATrashedFolder);
    fixtures.trash(trashedFolder);
    fixtures.forgetRecordedChanges();
  }

  @Test
  @DisplayName("a caller without a role is recorded with the item and the request's trace, and gets no user row")
  void aRefusalByRoleInTheSecurityChainIsRecorded() {
    expectDenied(asked(HttpMethod.GET, itemPath(report), holdingNoRole(alice())));

    assertThat(recordedRefusals()).containsExactly(refusal("read", report, DENIED));
    assertThat(fixtures.rowsOf("app_user")).isZero();
  }

  @Test
  @DisplayName("a caller whose role is too low for the operation alone is recorded in the same way")
  void aRefusalByRoleAtTheOperationIsRecorded() {
    expectDenied(asked(HttpMethod.DELETE, itemPath(report), holdingOnly(alice(), "list", "read", "write")));

    assertThat(recordedRefusals()).containsExactly(refusal("delete", report, DENIED));
  }

  @Test
  @DisplayName("a refusal by role stores no id the company does not have")
  void aRefusalByRoleStoresNoUncheckedId() {
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 0, 'Foreign', 'seed', 'seed')
        """.formatted(fixtures.rootOf(GLOBEX)));
    fixtures.forgetRecordedChanges();

    expectDenied(asked(HttpMethod.GET, itemPath(fixtures.idOf(GLOBEX, "Foreign")), holdingNoRole(alice())));
    expectDenied(asked(HttpMethod.GET, itemPath(MISSING_ITEM), holdingNoRole(alice())));

    assertThat(recordedRefusals()).hasSize(2).containsOnly(refusal("read", null, DENIED));
  }

  @Test
  @DisplayName("a refusal by role for an operation or for no id at all names no item, even when an item has the id")
  void aRefusalByRoleWithoutAnItemIsRecordedAsARequest() {
    expectDenied(asked(HttpMethod.GET, operationPath(wireIdOf(report)), holdingNoRole(alice())));
    expectDenied(asked(HttpMethod.POST, TOP_LEVEL, holdingNoRole(alice())));

    assertThat(recordedRefusals())
        .containsExactly(refusal("read", null, DENIED), refusal("create", null, DENIED));
  }

  @Test
  void aRefusalByRoleInAnUnknownOrganizationIsNotRecorded() {
    expectDenied(asked(HttpMethod.GET, itemPath(report), holdingNoRole(memberOf("nowhere", ALICE))));

    assertThat(recordedRefusals()).isEmpty();
  }

  @Test
  @DisplayName("a refusal by role of a token without an organization is answered as before and not recorded")
  void aRefusalByRoleWithoutAnOrganizationIsNotRecorded() {
    try (LogCapture log = LogCapture.open(AuditedRefusals.class.getName(), Level.ERROR)) {
      expectDenied(asked(HttpMethod.GET, itemPath(report), holdingNoRole(withoutOrganization(ALICE))));

      assertThat(log.events()).isEmpty();
    }

    assertThat(recordedRefusals()).isEmpty();
  }

  @Test
  void aRefusalByPolicyIsRecorded() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_READ);
    fixtures.forgetRecordedChanges();

    expectDenied(renamed(report, "{\"name\": \"plan.txt\"}"));

    assertThat(recordedRefusals()).containsExactly(refusal("update", report, DENIED));
  }

  @Test
  @DisplayName("an upload over the storage limit is recorded with the limit's figures")
  void aRefusalByStorageLimitIsRecordedWithItsFigures() {
    fixtures.limitUserStorage(ACME_ID, ALICE, 1);

    expectProblem(uploaded(), HttpStatus.FORBIDDEN, ProblemTypes.QUOTA_EXCEEDED);

    assertThat(recordedRefusals()).containsExactly(quotaRefusal(projects, """
        {"scope": "user", "limitBytes": 1, "usedBytes": 0, "requestedBytes": 15}
        """));
  }

  @Test
  @DisplayName("without a declared length the record names no requested bytes")
  void aRefusalByStorageLimitOfUnknownLengthNamesNoRequestedBytes() {
    fixtures.limitUserStorage(ACME_ID, ALICE, 1);

    WebTestClient.ResponseSpec response = client.mutateWith(alice()).post()
        .uri(filesPath(projects) + "?name=notes.txt")
        .header("traceparent", ClientTrace.TRACEPARENT)
        .body(Flux.just("Meeting ", "at noon"), String.class)
        .exchange();

    expectProblem(response, HttpStatus.FORBIDDEN, ProblemTypes.QUOTA_EXCEEDED);
    assertThat(recordedRefusals()).containsExactly(quotaRefusal(projects, """
        {"scope": "user", "limitBytes": 1, "usedBytes": 0}
        """));
  }

  @Test
  @DisplayName("a storage limit reached only at the commit leaves the refusal and no version")
  void aStorageLimitReachedAtTheCommitIsRecordedAfterTheRollback() {
    Mono<HttpStatus> answer = fixtures.answeredOnceTheOtherCommitted(
        "update company_storage set limit_bytes = used_bytes where company_id = 1",
        () -> HttpStatus.valueOf(uploaded().returnResult(Void.class).getStatus().value()));

    FixtureDatabase.expectAnswer(answer, HttpStatus.FORBIDDEN);

    assertThat(recordedRefusals()).containsExactly(quotaRefusal(projects, """
        {"scope": "company", "limitBytes": 100, "usedBytes": 100, "requestedBytes": 15}
        """));
    assertThat(fixtures.rowsOf("version")).isEqualTo(1);
    assertThat(fixtures.rowsOf("audit.record where outcome = 'succeeded' and subject <> 'storage-limit'")).isZero();
    assertThat(fixtures.rowsOf("audit.record where subject = 'storage-limit'")).isOne();
  }

  @Test
  @DisplayName("a 404 that hides an item is recorded with it, in the trash and out of it")
  void aNotFoundThatHidesAnItemIsRecorded() {
    expectNotFound(asked(HttpMethod.GET, itemPath(hidden), alice()));
    expectNotFound(asked(HttpMethod.GET, childrenPath(hidden), alice()));
    expectNotFound(asked(HttpMethod.DELETE, trashedItemPath(hiddenInTheTrash), alice()));
    expectNotFound(asked(HttpMethod.POST, restorationPath(hiddenInTheTrash), alice()));

    assertThat(recordedRefusals()).containsExactly(
        refusal("read", hidden, FOUND_NOTHING),
        refusal("read", hidden, FOUND_NOTHING),
        refusal("delete", hiddenInTheTrash, FOUND_NOTHING),
        refusal("create", hiddenInTheTrash, FOUND_NOTHING));
  }

  @Test
  @DisplayName("a move or copy to a hidden folder is recorded with that folder, which the answer does not name")
  void aHiddenDestinationIsRecordedAndNotNamedInTheAnswer() {
    String destination = "{\"parentId\": \"%s\"}".formatted(wireIdOf(hidden));

    String answerToTheMove = missingDestinationOf(renamed(report, destination));
    String answerToTheCopy = missingDestinationOf(copied(report, destination));

    assertThat(recordedRefusals()).containsExactly(
        refusal("update", hidden, FOUND_NOTHING), refusal("create", hidden, FOUND_NOTHING));
    assertThat(answerToTheMove).doesNotContain("\"" + hidden + "\"", "referencedItemId");
    assertThat(answerToTheCopy).doesNotContain("\"" + hidden + "\"", "referencedItemId");
  }

  @Test
  @DisplayName("a missing, malformed, trashed or unsuitable destination is not recorded, nor is the item in the path")
  void aDestinationThatHidesNothingIsNotRecorded() {
    for (String wireId : List.of(wireIdOf(MISSING_ITEM), "007", wireIdOf(trashed), wireIdOf(report))) {
      String destination = "{\"parentId\": \"%s\"}".formatted(wireId);

      missingDestinationOf(renamed(archive, destination));
      missingDestinationOf(copied(report, destination));
    }

    missingDestinationOf(renamed(hidden, "{\"parentId\": \"007\"}"));

    assertThat(recordedRefusals()).isEmpty();
  }

  @Test
  @DisplayName("a 404 that hides nothing is not recorded")
  void aNotFoundThatHidesNothingIsNotRecorded() {
    List<String> readsOfNothing = List.of(
        itemPath(MISSING_ITEM),
        "/api/v1/items/007",
        thumbnailPath(report),
        contentPath(report),
        contentPath(report, MISSING_ITEM),
        contentPath(archive),
        childrenPath(report),
        itemPath(trashed),
        itemPath(hiddenInTheTrash),
        operationPath(wireIdOf(report)));

    for (String path : readsOfNothing) {
      asked(HttpMethod.GET, path, alice()).expectStatus().isNotFound();
    }

    expectNotFound(asked(HttpMethod.DELETE, trashedItemPath(trashedBelowATrashedFolder), alice()));
    expectNotFound(asked(HttpMethod.DELETE, trashedItemPath(archive), alice()));
    expectNotFound(asked(HttpMethod.POST, restorationPath(archive), alice()));
    expectNotFound(asked(HttpMethod.DELETE, trashedItemPath(hidden), alice()));

    assertThat(recordedRefusals()).isEmpty();
  }

  @Test
  @DisplayName("a 401, 400, 409, 412 or 422 is not recorded")
  void anotherRefusalIsNotRecorded() {
    client.get().uri(itemPath(report)).exchange().expectStatus().isUnauthorized();
    asked(HttpMethod.GET, itemPath(report), memberOf("nowhere", ALICE)).expectStatus().isUnauthorized();
    asked(HttpMethod.GET, TOP_LEVEL + "?limit=0", alice()).expectStatus().isBadRequest();
    renamed(report, "{\"name\": \"Archive\"}").expectStatus().isEqualTo(HttpStatus.CONFLICT);
    client.mutateWith(alice()).patch().uri(itemPath(report))
        .header(HttpHeaders.IF_MATCH, "\"0000000000000000000000\"")
        .contentType(MERGE_PATCH)
        .bodyValue("{\"name\": \"plan.txt\"}")
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.PRECONDITION_FAILED);
    copied(archive, "{\"parentId\": \"%s\"}".formatted(wireIdOf(projects)))
        .expectStatus().isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);

    assertThat(recordedRefusals()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("a refusal that cannot be recorded is answered as before, by policy and by role, with one ERROR line")
  void aRefusalThatCannotBeRecordedIsAnsweredAsBefore(boolean byRole) {
    JwtMutator caller = alice();

    if (byRole) {
      caller = holdingNoRole(alice());
    }

    Map<String, Object> recordedAnswer = answerWithoutItsRequestId(asked(HttpMethod.GET, itemPath(hidden), caller));
    fixtures.forgetRecordedChanges();
    fixtures.run("revoke execute on " + FUNCTION + " from " + APPLICATION_ROLE);

    try (LogCapture log = LogCapture.open(AuditedRefusals.class.getName(), Level.ERROR)) {
      Map<String, Object> unrecordedAnswer =
          answerWithoutItsRequestId(asked(HttpMethod.GET, itemPath(hidden), caller));

      assertThat(unrecordedAnswer).isEqualTo(recordedAnswer);
      assertThat(log.events()).hasSize(1);
      expectLineAboutTheMissingGrant(log.events().getFirst());
    } finally {
      fixtures.run("grant execute on " + FUNCTION + " to " + APPLICATION_ROLE);
    }

    assertThat(recordedRefusals()).isEmpty();
  }

  private static void expectLineAboutTheMissingGrant(ILoggingEvent line) {
    assertThat(line.getLevel()).isEqualTo(Level.ERROR);
    assertThat(LogCapture.keysOf(line)).containsExactly("http.request.id", "error.type", "error.message");
    assertThat(LogCapture.keyValueOf(line, "error.type"))
        .isEqualTo(PermissionDeniedDataAccessException.class.getName());
  }

  private WebTestClient.ResponseSpec asked(HttpMethod method, String path, JwtMutator caller) {
    return client.mutateWith(caller).method(method).uri(path)
        .header("traceparent", ClientTrace.TRACEPARENT)
        .exchange();
  }

  private WebTestClient.ResponseSpec renamed(long itemId, String mergePatch) {
    return client.mutateWith(alice()).patch().uri(itemPath(itemId))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .contentType(MERGE_PATCH)
        .bodyValue(mergePatch)
        .exchange();
  }

  private WebTestClient.ResponseSpec copied(long fileId, String newCopy) {
    return client.mutateWith(alice()).post().uri(copiesPath(fileId))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .header(HttpHeaders.CONTENT_TYPE, "application/json")
        .bodyValue(newCopy)
        .exchange();
  }

  private WebTestClient.ResponseSpec uploaded() {
    return client.mutateWith(alice()).post().uri(filesPath(projects) + "?name=notes.txt")
        .header("traceparent", ClientTrace.TRACEPARENT)
        .bodyValue(NOTES)
        .exchange();
  }

  private static void expectDenied(WebTestClient.ResponseSpec response) {
    expectProblem(response, HttpStatus.FORBIDDEN, ProblemTypes.PERMISSION_DENIED);
  }

  private static void expectNotFound(WebTestClient.ResponseSpec response) {
    expectProblem(response, HttpStatus.NOT_FOUND, ProblemTypes.ITEM_NOT_FOUND);
  }

  private static String missingDestinationOf(WebTestClient.ResponseSpec response) {
    String answer = response
        .expectStatus().isNotFound()
        .expectBody(String.class)
        .returnResult().getResponseBody();

    assertThat(answer).contains(ProblemTypes.ITEM_NOT_FOUND, "/parentId");

    return answer;
  }

  private static Map<String, Object> answerWithoutItsRequestId(WebTestClient.ResponseSpec response) {
    Map<String, Object> answer = response
        .expectBody(new ParameterizedTypeReference<Map<String, Object>>() {})
        .returnResult().getResponseBody();

    assertThat(answer).containsKey("requestId");

    Map<String, Object> comparedAnswer = new HashMap<>(Objects.requireNonNull(answer));
    comparedAnswer.remove("requestId");

    return comparedAnswer;
  }

  private List<RecordedRefusal> recordedRefusals() {
    return RecordedRefusal.allIn(fixtures);
  }

  private static RecordedRefusal refusal(String action, @Nullable Long itemId, String problemCode) {
    String subject = "item";

    if (itemId == null) {
      subject = "request";
    }

    return new RecordedRefusal(
        ACME_ID, ALICE, ClientTrace.TRACE_ID, subject, action, itemId, problemCode, json("{}"));
  }

  private static RecordedRefusal quotaRefusal(long itemId, String detailsJson) {
    return new RecordedRefusal(
        ACME_ID, ALICE, ClientTrace.TRACE_ID, "item", "create", itemId, QUOTA, json(detailsJson));
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingNoRole;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("An item read by its id")
class ItemByIdIT {


  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long newestVersionOfTheReport;

  @BeforeEach
  void seedFilesWithAndWithoutVersionsAndAClosedFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (0, 'Closed'), (0, 'Binned'), (1, 'report.pdf'), (1, 'empty.txt')
        """);
    long closed = fixtures.idOf(ACME, "Closed");
    long binned = fixtures.idOf(ACME, "Binned");
    fixtures.insertChildren(closed, "kind_rank, name", "(1, 'for-alice.txt'), (1, 'alices.txt'), (1, 'beside.txt')");
    fixtures.insertChildren(binned, "kind_rank, name", "(1, 'binned-note.txt')");
    fixtures.run("update node set deleted_at = now() where node_id = " + binned);
    fixtures.run("update node set owner = '%s' where name = 'alices.txt'".formatted(ALICE));
    fixtures.writePolicy(closed, EVERYONE, 0);
    fixtures.writePolicy(fixtures.idOf(ACME, "for-alice.txt"), attributesOf(ALICE), 2);

    report = fixtures.idOf(ACME, "report.pdf");
    fixtures.writeVersion(report, "acme/report/1", 1000, "2026-12-01T10:00:00Z");
    newestVersionOfTheReport = fixtures.writeVersion(report, "acme/report/2", 2500, "2026-12-02T10:00:00Z");
  }

  @Test
  @DisplayName("a file comes with its current version, its size and its parent")
  void aFileComesWithItsCurrentVersionSizeAndParent() {
    Item file = itemAt(itemPath(report), alice());

    assertThat(file.getName()).isEqualTo("report.pdf");
    assertThat(file.getKind()).isEqualTo(NodeKind.FILE);
    assertThat(file.getVersion()).isEqualTo(wireIdOf(newestVersionOfTheReport));
    assertThat(file.getSizeBytes()).isEqualTo(2500L);
    assertThat(file.getParentId()).isEqualTo(wireIdOf(projects));
    assertThat(file.getCapabilities().getRead()).isTrue();
  }

  @Test
  @DisplayName("a top-level folder has no version and names no parent")
  void aTopLevelFolderHasNoVersionAndNamesNoParent() {
    Item folder = itemAt(itemPath(projects), alice());

    assertThat(folder.getKind()).isEqualTo(NodeKind.FOLDER);
    assertThat(folder.getVersion()).isNull();
    assertThat(folder.getParentId()).isNull();
  }

  @Test
  void aFileWithoutAVersionNamesNone() {
    Item file = itemAt(itemPath(fixtures.idOf(ACME, "empty.txt")), alice());

    assertThat(file.getVersion()).isNull();
  }

  @Test
  @DisplayName("a caller who may see a file but not read it gets no version, as the version list refuses them")
  void aCallerWhoMayNotReadTheFileGetsNoVersion() {
    Item file = itemAt(itemPath(report), holdingOnly(alice(), "list"));

    assertThat(file.getCapabilities().getRead()).isFalse();
    assertThat(file.getSizeBytes()).isEqualTo(2500L);
    assertThat(file.getVersion()).isNull();
  }

  @Test
  @DisplayName("the BASIC view returns what a listing returns")
  void theBasicViewReturnsWhatAListingReturns() {
    Node listed = pageAt(client, childrenPath(projects), alice()).getItems().stream()
        .filter(child -> child.getName().equals("report.pdf"))
        .findFirst()
        .orElseThrow();

    Item basic = itemAt(itemPath(report) + "?view=BASIC", alice());

    assertThat(basic.getVersion()).isNull();
    assertThat(basic).usingRecursiveComparison().ignoringFields("version").isEqualTo(listed);
  }

  @Test
  @DisplayName("an item shared with the caller names no parent: its folder is one the caller may not list")
  void aSharedItemNamesNoParent() {
    Item shared = itemAt(itemPath(fixtures.idOf(ACME, "for-alice.txt")), alice());

    assertThat(shared.getParentId()).isNull();
    assertThat(shared.getCapabilities().getRead()).isTrue();
  }

  @Test
  @DisplayName("the owner of an item in a folder hidden from them reads it with list; the item beside it is not found")
  void theOwnerReadsTheirItemInAHiddenFolder() {
    Item owned = itemAt(itemPath(fixtures.idOf(ACME, "alices.txt")), alice());

    assertThat(owned.getCapabilities().getList()).isFalse();
    assertThat(owned.getCapabilities().getRead()).isFalse();
    expectNotFound(itemPath(fixtures.idOf(ACME, "beside.txt")));
  }

  @Test
  @DisplayName("an item the caller may not see, a trashed one, one below a trashed folder, the root and an absent id "
      + "answer alike")
  void whatTheCallerMayNotSeeAnswersLikeAnAbsentId() {
    List<String> unseen = List.of(
        itemPath(fixtures.idOf(ACME, "beside.txt")),
        itemPath(fixtures.idOf(ACME, "Binned")),
        itemPath(fixtures.idOf(ACME, "binned-note.txt")),
        itemPath(fixtures.rootOf(ACME)),
        "/api/v1/items/abc",
        "/api/v1/items/0" + report,
        "/api/v1/items/999999");

    Map<String, Object> absentIdAnswer = problemOfTheItem("/api/v1/items/999999");

    for (String path : unseen) {
      assertThat(problemOfTheItem(path)).as(path).isEqualTo(absentIdAnswer);
    }
  }

  @Test
  @DisplayName("a file carries its content type, read by id and listed")
  void aFileCarriesItsContentType() {
    fixtures.run("update node set content_type = 'application/pdf' where node_id = " + report);

    Item file = itemAt(itemPath(report), alice());
    Node listedFile = pageAt(client, childrenPath(projects), alice()).getItems().stream()
        .filter(child -> child.getName().equals("report.pdf"))
        .findFirst()
        .orElseThrow();

    assertThat(file.getContentType()).isEqualTo("application/pdf");
    assertThat(listedFile.getContentType()).isEqualTo("application/pdf");
  }

  @Test
  @DisplayName("ids travel as JSON strings, in an item and in a listing")
  void idsTravelAsJsonStrings() {
    client.mutateWith(alice()).get().uri(itemPath(report)).exchange()
        .expectStatus().isOk()
        .expectBody()
        .jsonPath("$.id").isEqualTo(wireIdOf(report))
        .jsonPath("$.parentId").isEqualTo(wireIdOf(projects))
        .jsonPath("$.version").isEqualTo(wireIdOf(newestVersionOfTheReport));
    client.mutateWith(alice()).get().uri(childrenPath(projects)).exchange()
        .expectStatus().isOk()
        .expectBody()
        .jsonPath("$.items[*].id").value(ids -> assertThat((List<?>) ids).isNotEmpty().allMatch(String.class::isInstance));
  }

  @Test
  @DisplayName("an id spelled with a sign does not reach the item, so one item has one address")
  void anIdSpelledWithASignDoesNotReachTheItem() {
    client.mutateWith(alice()).get().uri(URI.create("/api/v1/items/%2B" + report)).exchange()
        .expectStatus().isBadRequest();
  }

  @Test
  @DisplayName("the ETag is the hash of the very bytes the caller receives")
  void theTagIsTheHashOfTheBytesReceived() throws NoSuchAlgorithmException {
    EntityExchangeResult<byte[]> answer = client.mutateWith(alice()).get().uri(itemPath(report)).exchange()
        .expectStatus().isOk()
        .expectBody()
        .returnResult();
    byte[] receivedBytes = Objects.requireNonNull(answer.getResponseBody());
    byte[] digest = Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(receivedBytes), 16);
    String tagOfTheBytes = "\"" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest) + "\"";

    assertThat(answer.getResponseHeaders().getETag()).isEqualTo(tagOfTheBytes);
  }

  @Test
  @DisplayName("carries a strong ETag; a request naming it is answered 304 without a body")
  void aMatchingIfNoneMatchIsAnswered304() {
    String tag = tagAt(itemPath(report));

    assertThat(tag).startsWith("\"").doesNotStartWith("W/");

    client.mutateWith(alice()).get().uri(itemPath(report))
        .header(HttpHeaders.IF_NONE_MATCH, tag)
        .exchange()
        .expectStatus().isNotModified()
        .expectHeader().valueEquals(HttpHeaders.ETAG, tag)
        .expectBody().isEmpty();
  }

  @Test
  @DisplayName("the ETag changes when what the caller may do changes, and an old one is answered in full")
  void theTagChangesWithTheCallersCapabilities() {
    String tagBefore = tagAt(itemPath(report));

    fixtures.writePolicy(report, EVERYONE, 2);
    String tagAfter = tagAt(itemPath(report));

    assertThat(tagAfter).isNotEqualTo(tagBefore);
    client.mutateWith(alice()).get().uri(itemPath(report))
        .header(HttpHeaders.IF_NONE_MATCH, tagBefore)
        .exchange()
        .expectStatus().isOk();
  }

  @Test
  void eachViewHasItsOwnTag() {
    assertThat(tagAt(itemPath(report) + "?view=BASIC")).isNotEqualTo(tagAt(itemPath(report)));
  }

  @Test
  @DisplayName("metadata keys come in one order, so every instance computes the same tag for an unchanged item")
  void metadataKeysComeInOneOrder() {
    fixtures.run("""
        update node set user_metadata = '{"hotel": "h", "alpha": "a", "golf": "g", "bravo": "b", "foxtrot": "f",
                                          "charlie": "c", "echo": "e", "delta": "d"}'
        where node_id = %d
        """.formatted(report));

    Item file = itemAt(itemPath(report), alice());

    assertThat(file.getMetadata().keySet())
        .containsExactly("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel");
  }

  @Test
  @DisplayName("an item and its current version are read from one snapshot")
  void anItemAndItsVersionAreReadFromOneSnapshot() {
    try (StatementLog statements = StatementLog.open()) {
      itemAt(itemPath(report), alice());

      String begin = statements.statements().stream()
          .filter(statement -> statement.startsWith("BEGIN"))
          .findFirst()
          .orElseThrow();
      List<String> insideTheTransaction = statements.onlyTransactionBegunBy(begin);

      assertThat(begin).contains("REPEATABLE READ");
      assertThat(statements.statementsOn("version")).isNotEmpty().isSubsetOf(insideTheTransaction);
      assertThat(statements.statementsOn("node_permission")).isNotEmpty().isSubsetOf(insideTheTransaction);
    }
  }

  @Test
  void requiresTheListRole() {
    client.mutateWith(holdingNoRole(alice())).get().uri(itemPath(report)).exchange()
        .expectStatus().isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void requiresAToken() {
    client.get().uri(itemPath(report)).exchange()
        .expectStatus().isUnauthorized();
  }

  private Item itemAt(String path, JwtMutator caller) {
    return ListingRequests.bodyAt(client, path, caller, Item.class);
  }

  private String tagAt(String path) {
    EntityExchangeResult<byte[]> answer = client.mutateWith(alice()).get().uri(path).exchange()
        .expectStatus().isOk()
        .expectBody()
        .returnResult();

    return Objects.requireNonNull(answer.getResponseHeaders().getETag());
  }

  private Map<String, Object> problemOfTheItem(String path) {
    EntityExchangeResult<Map<String, Object>> answer = client.mutateWith(alice()).get().uri(path).exchange()
        .expectStatus().isNotFound()
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody(new ParameterizedTypeReference<Map<String, Object>>() { })
        .returnResult();
    Map<String, Object> problem = new HashMap<>(Objects.requireNonNull(answer.getResponseBody()));

    assertThat(problem).containsEntry("type", ITEM_NOT_FOUND).containsKeys("requestId", "instance", "traceId");
    problem.remove("requestId");
    problem.remove("instance");
    problem.remove("traceId");

    return problem;
  }

  private void expectNotFound(String path) {
    ListingRequests.expectProblem(client, path, alice(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }
}

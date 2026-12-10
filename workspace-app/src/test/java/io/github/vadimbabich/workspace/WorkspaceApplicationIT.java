package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
class WorkspaceApplicationIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long folder;

  @BeforeEach
  void seed() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme')");
    fixtures.writeDefaultPolicy("acme");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'folder', 'seed', 'seed')
        """.formatted(fixtures.rootOf("acme")));
    folder = fixtures.idOf("acme", "folder");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, size_bytes, created_by, owner) values
          (1, %1$d, 1, 'b-notes.txt', 200, 'seed', 'seed'),
          (1, %1$d, 0, 'Invoices', 0, 'seed', 'seed'),
          (1, %1$d, 1, 'a-report.pdf', 100, 'seed', 'seed')
        """.formatted(folder));
  }

  @Test
  void aFolderListsFoldersFirstThenFilesByName() {
    NodePage page = client.mutateWith(TestCallers.acmeMember())
        .get().uri(ListingRequests.childrenPath(folder) + "?limit=10")
        .exchange()
        .expectStatus().isOk()
        .expectBody(NodePage.class)
        .returnResult().getResponseBody();

    assertThat(page).isNotNull();
    assertThat(page.getItems()).extracting(Node::getName)
        .containsExactly("Invoices", "a-report.pdf", "b-notes.txt");
    assertThat(page.getItems().getFirst().getKind()).isEqualTo(NodeKind.FOLDER);
  }

  @Test
  void namesSortByteByByteSoCapitalsPrecedeLowercaseAndAccentsComeLast() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'Sorting', 'seed', 'seed')
        """.formatted(folder));
    long sorting = fixtures.idOf("acme", "Sorting");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %1$d, 1, 'a', 'seed', 'seed'),
          (1, %1$d, 1, 'Ä', 'seed', 'seed'),
          (1, %1$d, 1, 'B', 'seed', 'seed')
        """.formatted(sorting));

    NodePage page = client.mutateWith(TestCallers.acmeMember())
        .get().uri(ListingRequests.childrenPath(sorting) + "?limit=10")
        .exchange()
        .expectStatus().isOk()
        .expectBody(NodePage.class)
        .returnResult().getResponseBody();

    assertThat(page).isNotNull();
    assertThat(page.getItems()).extracting(Node::getName).containsExactly("B", "a", "Ä");
  }

  @ParameterizedTest
  @ValueSource(ints = {-5, 1000})
  void aLimitOutsideTheContractIsABadRequest(int limit) {
    client.mutateWith(TestCallers.acmeMember())
        .get().uri(ListingRequests.childrenPath(folder) + "?limit=" + limit)
        .exchange()
        .expectStatus().isBadRequest();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "0", "02", "-1", "abc", "9007199254740992", "12345678901234567", "9223372036854775808",
      "0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f"})
  void aFolderIdTheContractAdmitsButNoFolderCarriesIsNotFound(String folderId) {
    client.mutateWith(TestCallers.acmeMember())
        .get().uri("/api/v1/folders/" + folderId + "/children")
        .exchange()
        .expectStatus().isNotFound();
  }

  @ParameterizedTest
  @ValueSource(strings = {"+2", "a b", "~", "a.b", "...", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
  void aFolderIdTheContractRefusesIsABadRequest(String folderId) {
    client.mutateWith(TestCallers.acmeMember())
        .get().uri("/api/v1/folders/" + folderId + "/children")
        .exchange()
        .expectStatus().isBadRequest();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "/api/v1/folders/~/children", "/api/v1/folders/~/descendants", "/api/v1/folders/~/tree", "/api/v1/items/~",
      "/api/v1/files/~/versions"})
  void aCallerHoldingNoRoleIsRefusedBeforeTheIdIsRead(String path) {
    client.mutateWith(TestCallers.holdingNoRole(TestCallers.acmeMember()))
        .get().uri(path)
        .exchange()
        .expectStatus().isForbidden();
  }

  @Test
  void aCallerWhoMayOnlyListIsRefusedTheVersionsOfAnyFile() {
    client.mutateWith(TestCallers.holdingOnly(TestCallers.acmeMember(), "list"))
        .get().uri("/api/v1/files/abc/versions")
        .exchange()
        .expectStatus().isForbidden();
  }

  @Test
  void theApiRefusesACallerWithoutAToken() {
    client.get().uri(ListingRequests.childrenPath(1)).exchange().expectStatus().isUnauthorized();
  }

  @Test
  void theApplicationPortServesNoManagementEndpoint() {
    client.get().uri("/actuator/prometheus").exchange().expectStatus().isNotFound();
    client.get().uri("/actuator/health/readiness").exchange().expectStatus().isNotFound();
  }
}

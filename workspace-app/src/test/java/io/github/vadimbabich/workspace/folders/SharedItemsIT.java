package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.ListingRequests.SHARED_ITEMS;
import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.everyPageOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CURSOR_OF_ANOTHER_QUERY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.SHARED_ITEM_READS_AT_CAPACITY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TOO_MANY_SHARED_ITEM_READS;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingNoRole;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Sinks;

@WorkspaceIntegrationTest
@DisplayName("Shared with me: what the caller may see but cannot reach by browsing")
class SharedItemsIT {


  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  SharedItemReadLimits sharedItemReads;

  @BeforeEach
  void seedAClosedFolderWithItemsOpenedOneByOne() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (0, 'Closed'), (0, 'Binned'), (1, 'open.txt')
        """);
    long closed = fixtures.idOf(ACME, "Closed");
    long binned = fixtures.idOf(ACME, "Binned");
    fixtures.insertChildren(closed, "kind_rank, name", """
        (0, 'Inner'), (0, 'Alices-folder'), (0, 'Deep-bin'),
        (1, 'for-alice.txt'), (1, 'for-everyone.txt'), (1, 'alices-own.txt'), (1, 'hidden.txt')
        """);
    long inner = fixtures.idOf(ACME, "Inner");
    fixtures.insertChildren(inner, "kind_rank, name", "(1, 'inside-inner.txt')");
    fixtures.insertChildren(binned, "kind_rank, name", "(1, 'in-the-bin.txt')");
    long alicesFolder = fixtures.idOf(ACME, "Alices-folder");
    fixtures.insertChildren(alicesFolder, "kind_rank, name", "(1, 'in-alices-folder.txt')");
    long deepBin = fixtures.idOf(ACME, "Deep-bin");
    fixtures.insertChildren(deepBin, "kind_rank, name", "(0, 'Below-the-bin')");
    fixtures.insertChildren(fixtures.idOf(ACME, "Below-the-bin"), "kind_rank, name", "(1, 'deep-in-the-bin.txt')");
    fixtures.run("update node set deleted_at = now() where node_id = " + deepBin);
    fixtures.run("update node set deleted_at = now() where node_id = " + binned);
    fixtures.run("""
        update node set owner = '%s' where name in ('alices-own.txt', 'Alices-folder', 'in-alices-folder.txt')
        """.formatted(ALICE));

    fixtures.writePolicy(closed, EVERYONE, 0);
    fixtures.writePolicy(inner, attributesOf(ALICE), 2);
    fixtures.writePolicy(fixtures.idOf(ACME, "for-alice.txt"), attributesOf(ALICE), 2);
    fixtures.writePolicy(fixtures.idOf(ACME, "for-everyone.txt"), EVERYONE, 1);
    fixtures.writePolicy(fixtures.idOf(ACME, "open.txt"), attributesOf(ALICE), 2);
    fixtures.writePolicy(fixtures.idOf(ACME, "in-the-bin.txt"), attributesOf(ALICE), 2);
    fixtures.writePolicy(fixtures.idOf(ACME, "deep-in-the-bin.txt"), attributesOf(ALICE), 2);
    fixtures.writePolicy(projects, attributesOf(ALICE), 4);
  }

  @Test
  @DisplayName("returns what a policy of the item's own opens to the caller or to everyone, and what the caller owns")
  void returnsWhatAnOwnPolicyOrOwnershipOpens() {
    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(namesOf(shared))
        .containsExactly("Alices-folder", "Inner", "alices-own.txt", "for-alice.txt", "for-everyone.txt");
    assertThat(shared.getNextCursor()).isNull();
  }

  @Test
  @DisplayName("returns to another caller only what is opened to everyone")
  void returnsToAnotherCallerOnlyWhatIsOpenedToEveryone() {
    NodePage shared = pageAt(client, SHARED_ITEMS, heidi());

    assertThat(namesOf(shared)).containsExactly("for-everyone.txt");
  }

  @Test
  @DisplayName("names no parent: the folder holding each item is one the caller may not list")
  void namesNoParent() {
    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(shared.getItems()).extracting(Node::getParentId).containsOnlyNulls();
  }

  @Test
  @DisplayName("says what the caller may do with each item")
  void saysWhatTheCallerMayDoWithEachItem() {
    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(shared.getItems())
        .extracting(Node::getName, item -> item.getCapabilities().getList(), item -> item.getCapabilities().getRead())
        .containsExactly(
            tuple("Alices-folder", true, false),
            tuple("Inner", true, true),
            tuple("alices-own.txt", false, false),
            tuple("for-alice.txt", false, true),
            tuple("for-everyone.txt", false, false));
  }

  @Test
  @DisplayName("leaves out what browsing reaches: a shared folder's contents, an open item, a top-level folder")
  void leavesOutWhatBrowsingReaches() {
    NodePage topLevel = pageAt(client, TOP_LEVEL, alice());
    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(namesOf(topLevel)).contains("Projects");
    assertThat(namesOf(shared)).doesNotContain("inside-inner.txt", "open.txt", "Projects", "hidden.txt", "Closed");
  }

  @Test
  @DisplayName("leaves out an item below a trashed folder at any depth, even with a policy of its own")
  void leavesOutAnItemBelowATrashedFolder() {
    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(namesOf(shared)).doesNotContain("in-the-bin.txt", "deep-in-the-bin.txt");
  }

  @Test
  @DisplayName("lists an owned folder in a closed one, but not what the owner reaches by browsing it")
  void listsAnOwnedFolderButNotWhatBrowsingItReaches() {
    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(namesOf(shared)).contains("Alices-folder").doesNotContain("in-alices-folder.txt");
  }

  @Test
  @DisplayName("never lists another company's item, even one opened to everyone there")
  void neverListsAnotherCompanysItem() {
    fixtures.run("insert into company (alias, name) values ('globex', 'Globex')");
    fixtures.writeDefaultPolicy("globex");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select company_id, node_id, 0, 'Globex-closed', 'seed', 'seed' from node
        where parent_id is null and company_id = (select company_id from company where alias = 'globex')
        """);
    long globexClosed = fixtures.idOf("globex", "Globex-closed");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select company_id, node_id, 1, 'globex-for-everyone.txt', 'seed', 'seed' from node where node_id = %d
        """.formatted(globexClosed));
    fixtures.writePolicy(globexClosed, EVERYONE, 0);
    fixtures.writePolicy(fixtures.idOf("globex", "globex-for-everyone.txt"), EVERYONE, 1);

    NodePage shared = pageAt(client, SHARED_ITEMS, alice());

    assertThat(namesOf(shared)).doesNotContain("globex-for-everyone.txt");
  }

  @Test
  @DisplayName("pages with a cursor that belongs to this list")
  void pagesWithACursorThatBelongsToThisList() {
    NodePage firstPage = pageAt(client, SHARED_ITEMS + "?limit=2", alice());

    List<Node> everyItem = everyPageOf(client, SHARED_ITEMS + "?limit=1", alice());

    assertThat(everyItem).extracting(Node::getName)
        .containsExactly("Alices-folder", "Inner", "alices-own.txt", "for-alice.txt", "for-everyone.txt");
    expectRefusal(client, TOP_LEVEL + "?cursor=" + firstPage.getNextCursor(), alice(), CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  void refusesAParameterItDoesNotDocument() {
    expectRefusal(client, SHARED_ITEMS + "?sort=name", alice(), INVALID_REQUEST);
  }

  @Test
  @DisplayName("a caller's second read of the list at once answers 429 with Retry-After, and other reads go on")
  void aCallersSecondReadAtOnceAnswersTooManyRequests() {
    pageAt(client, SHARED_ITEMS, alice());
    Sinks.One<String> alicesReadInFlight = Sinks.one();
    sharedItemReads.admitted(fixtures.appUserIdOf(ALICE), alicesReadInFlight.asMono()).toFuture();

    try {
      client.mutateWith(alice()).get().uri(SHARED_ITEMS).exchange()
          .expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
          .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "2")
          .expectBody().jsonPath("$.type").isEqualTo(TOO_MANY_SHARED_ITEM_READS);
      pageAt(client, TOP_LEVEL, alice());
      pageAt(client, SHARED_ITEMS, heidi());
    } finally {
      alicesReadInFlight.tryEmitValue("ended");
    }

    pageAt(client, SHARED_ITEMS, alice());
  }

  @Test
  @DisplayName("a read of the list beyond the instance's three at once answers 503 with Retry-After")
  void aReadBeyondTheInstancesLimitAnswersServiceUnavailable() {
    List<Sinks.One<String>> readsInFlight = new ArrayList<>();

    for (long otherCaller : List.of(-1L, -2L, -3L)) {
      Sinks.One<String> readInFlight = Sinks.one();
      sharedItemReads.admitted(otherCaller, readInFlight.asMono()).toFuture();
      readsInFlight.add(readInFlight);
    }

    try {
      client.mutateWith(alice()).get().uri(SHARED_ITEMS).exchange()
          .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
          .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "2")
          .expectBody().jsonPath("$.type").isEqualTo(SHARED_ITEM_READS_AT_CAPACITY);
    } finally {
      for (Sinks.One<String> readInFlight : readsInFlight) {
        readInFlight.tryEmitValue("ended");
      }
    }

    pageAt(client, SHARED_ITEMS, alice());
  }

  @Test
  void requiresTheListRole() {
    client.mutateWith(holdingNoRole(alice())).get().uri(SHARED_ITEMS).exchange()
        .expectStatus().isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void requiresAToken() {
    client.get().uri(SHARED_ITEMS).exchange()
        .expectStatus().isUnauthorized();
  }
}

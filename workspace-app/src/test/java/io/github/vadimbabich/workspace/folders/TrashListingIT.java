package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.ListingRequests.TRASH;
import static io.github.vadimbabich.workspace.support.ListingRequests.everyPageOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.restorationPath;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("The trash: the trashed items the caller may restore")
class TrashListingIT {

  private static final int ITEMS_OF_A_LARGE_TRASH = 20_000;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long readOnly;

  @BeforeEach
  void seedTrashedItemsTheCallerMayAndMayNotRestore() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (1, 'report.pdf'), (0, 'Archive'), (1, 'hidden.txt'), (1, 'live.txt'), (0, 'Read-only')
        """);
    long archive = fixtures.idOf(ACME, "Archive");
    readOnly = fixtures.idOf(ACME, "Read-only");
    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'went-with-archive.txt'), (1, 'trashed-before.txt')");
    fixtures.insertChildren(readOnly, "kind_rank, name", "(1, 'in-read-only.txt')");

    fixtures.writePolicy(fixtures.idOf(ACME, "hidden.txt"), EVERYONE, LEVEL_NONE);
    fixtures.writePolicy(readOnly, EVERYONE, LEVEL_READ);
    fixtures.run("""
        update node set deleted_at = now()
        where name in ('report.pdf', 'trashed-before.txt', 'Archive', 'hidden.txt', 'in-read-only.txt')
        """);
  }

  @Test
  @DisplayName("lists what was trashed itself and the caller may restore, folders first, then by name")
  void listsWhatWasTrashedItselfAndTheCallerMayRestore() {
    assertThat(namesWalking(client, TRASH, alice())).containsExactly("Archive", "report.pdf");
  }

  @Test
  @DisplayName("an item trashed below a trashed folder appears once that folder is restored")
  void anItemBelowATrashedFolderAppearsOnceTheFolderIsRestored() {
    long archive = fixtures.idOf(ACME, "Archive");

    client.mutateWith(alice()).post().uri(restorationPath(archive)).exchange()
        .expectStatus().isOk();

    assertThat(namesWalking(client, TRASH, alice())).containsExactly("report.pdf", "trashed-before.txt");
  }

  @Test
  @DisplayName("an item in a folder the caller may not write to appears once they may")
  void anItemInAFolderTheCallerMayNotWriteToAppearsOnceTheyMay() {
    fixtures.run("delete from acl.access_policy where node_id = " + readOnly);

    assertThat(namesWalking(client, TRASH, alice())).containsExactly("Archive", "in-read-only.txt", "report.pdf");
  }

  @Test
  @DisplayName("each item carries the time it was trashed and no parent, and what the caller could do with it if live")
  void eachItemCarriesTheTimeItWasTrashed() {
    long live = fixtures.idOf(ACME, "live.txt");

    client.mutateWith(alice()).delete().uri(itemPath(live)).exchange()
        .expectStatus().isNoContent();

    List<Node> trashedItems = everyPageOf(client, TRASH, alice());
    Node trashedThroughTheApi = trashedItems.get(1);

    assertThat(trashedItems).extracting(Node::getName).containsExactly("Archive", "live.txt", "report.pdf");
    assertThat(trashedThroughTheApi.getTrashedAt()).isCloseTo(OffsetDateTime.now(), within(1, ChronoUnit.MINUTES));
    assertThat(trashedThroughTheApi.getParentId()).isNull();
    assertThat(trashedThroughTheApi.getCapabilities().getDelete()).isTrue();
  }

  @Test
  @DisplayName("pages follow each other by the cursor, and the last carries none")
  void pagesFollowEachOtherByTheCursor() {
    NodePage firstPage = pageAt(client, TRASH + "?limit=1", alice());
    NodePage secondPage = pageAt(client, TRASH + "?limit=1&cursor=" + firstPage.getNextCursor(), alice());

    assertThat(namesOf(firstPage)).containsExactly("Archive");
    assertThat(namesOf(secondPage)).containsExactly("report.pdf");
    assertThat(secondPage.getNextCursor()).isNull();
  }

  @Test
  @DisplayName("a page of a trash of 20,000 items is answered in time, also while the table's statistics know of none")
  void aPageOfALargeTrashIsAnsweredInTime() {
    fixtures.run("update node set deleted_at = null where deleted_at is not null");
    fixtures.run("""
        insert into node (company_id, parent_id, created_by, owner, kind_rank, name)
        select 1, %d, 'seed', 'seed', 1, 'bulk-' || lpad(n::text, 5, '0') || '.txt'
        from generate_series(1, %d) n
        """.formatted(projects, ITEMS_OF_A_LARGE_TRASH));
    fixtures.run("analyze node");
    fixtures.run("update node set deleted_at = now() where name like 'bulk-%'");

    WebTestClient patientForFourSeconds = client.mutate()
        .responseTimeout(Duration.ofSeconds(4))
        .build();

    NodePage page = pageAt(patientForFourSeconds, TRASH + "?limit=3", alice());

    assertThat(namesOf(page)).containsExactly("bulk-00001.txt", "bulk-00002.txt", "bulk-00003.txt");
  }
}

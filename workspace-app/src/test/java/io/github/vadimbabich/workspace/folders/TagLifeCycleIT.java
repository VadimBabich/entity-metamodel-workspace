package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.MERGE_PATCH;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.restorationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.tagsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TAGS_BUSY;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.CompanyTag;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemTags;
import io.github.vadimbabich.workspace.support.ClientTrace;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.r2dbc.spi.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("An item's tags through its life")
class TagLifeCycleIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long report;
  private long archive;

  @BeforeEach
  void seedATaggedFileBesideAFolder() {
    long papers = fixtures.seedAcmeWithFolder("Papers");

    fixtures.insertChildren(papers, "kind_rank, name", "(1, 'report.pdf'), (0, 'Archive')");
    report = fixtures.idOf(ACME, "report.pdf");
    archive = fixtures.idOf(ACME, "Archive");
    fixtures.writeVersion(report, "1/report", 1_024, "2026-01-01T10:00:00Z");

    set(report, "Urgent");
    set(report, "Paid");
  }

  @Test
  @DisplayName("a copy carries the tags of its source, set by the copier, and makes no new tag")
  void aCopyCarriesTheTagsOfItsSource() {
    long copy = copyOfTheReportByAlice();

    assertThat(tagsOf(copy)).containsExactly("Paid", "Urgent");
    assertThat(tagsOf(report)).containsExactly("Paid", "Urgent");
    assertThat(fixtures.rowsOf("item_tag where node_id = %d and attached_by = '%s'".formatted(copy, ALICE)))
        .isEqualTo(2);
    assertThat(fixtures.rowsOf("tag")).isEqualTo(2);
  }

  @Test
  @DisplayName("a copy's tags are its own: removed from the source, they stay on the copy")
  void aCopysTagsAreItsOwn() {
    long copy = copyOfTheReportByAlice();

    fixtures.run("delete from item_tag where node_id = " + report);

    assertThat(tagsOf(copy)).containsExactly("Paid", "Urgent");
  }

  @Test
  void aCopyOfAnUntaggedFileHasNoTags() {
    fixtures.run("delete from item_tag");

    assertThat(tagsOf(copyOfTheReportByAlice())).isEmpty();
  }

  @Test
  @DisplayName("a copy of a file without tags does not wait for the company's tags")
  void aCopyOfAnUntaggedFileDoesNotWaitForTheCompanysTags() {
    fixtures.run("delete from item_tag");
    Connection otherChange = Objects.requireNonNull(fixtures.openConnection().block());
    String tagsHeld = "select pg_advisory_xact_lock(2, %d)".formatted(fixtures.companyIdOf(ACME));

    try {
      FixtureDatabase.execute(otherChange, "begin").block();
      FixtureDatabase.execute(otherChange, tagsHeld).block();

      assertThat(tagsOf(copyOfTheReportByAlice())).isEmpty();
    } finally {
      FixtureDatabase.close(otherChange).block();
    }
  }

  @Test
  @DisplayName("a renamed and moved item keeps its tags")
  void aRenamedAndMovedItemKeepsItsTags() {
    client.mutateWith(acmeMember()).patch().uri(itemPath(report))
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("name", "final.pdf", "parentId", wireIdOf(archive)))
        .exchange()
        .expectStatus().isOk();

    assertThat(tagsOf(report)).containsExactly("Paid", "Urgent");
  }

  @Test
  @DisplayName("a trashed item keeps its tags, and a restored one has them again")
  void aTrashedItemKeepsItsTagsAndARestoredOneHasThem() {
    client.mutateWith(acmeMember()).delete().uri(itemPath(report)).exchange().expectStatus().isNoContent();

    assertThat(fixtures.rowsOf("item_tag where node_id = " + report)).isEqualTo(2);
    assertThat(fixtures.rowsOf("tag")).isEqualTo(2);

    client.mutateWith(acmeMember()).post().uri(restorationPath(report)).exchange().expectStatus().isOk();

    assertThat(tagsOf(report)).containsExactly("Paid", "Urgent");
  }

  @Test
  @DisplayName("a purge takes the item's tags with it, and the tags only it carried")
  void aPurgeTakesTheItemsTagsWithIt() {
    set(archive, "Paid");
    client.mutateWith(acmeMember()).delete().uri(itemPath(report)).exchange().expectStatus().isNoContent();

    client.mutateWith(acmeMember()).delete().uri(trashedItemPath(report)).exchange()
        .expectStatus().is2xxSuccessful();

    assertThat(fixtures.rowsOf("item_tag where node_id = " + report)).isZero();
    assertThat(tagsOf(archive)).containsExactly("Paid");
    assertThat(fixtures.rowsOf("tag")).isOne();
  }

  @Test
  @DisplayName("a purge that waits too long for the company's tags is refused, and the item stays in the trash")
  void aPurgeThatWaitsTooLongForTheCompanysTagsIsRefused() {
    client.mutateWith(acmeMember()).delete().uri(itemPath(report)).exchange().expectStatus().isNoContent();
    Connection otherChange = Objects.requireNonNull(fixtures.openConnection().block());
    String tagsHeld = "select pg_advisory_xact_lock(2, %d)".formatted(fixtures.companyIdOf(ACME));

    try {
      FixtureDatabase.execute(otherChange, "begin").block();
      FixtureDatabase.execute(otherChange, tagsHeld).block();

      WebTestClient.ResponseSpec answer = client.mutateWith(acmeMember()).delete()
          .uri(trashedItemPath(report))
          .exchange();

      answer.expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "1");
      expectProblem(answer, HttpStatus.SERVICE_UNAVAILABLE, TAGS_BUSY);
    } finally {
      FixtureDatabase.close(otherChange).block();
    }

    assertThat(fixtures.isTrashed(report)).isTrue();
    assertThat(fixtures.rowsOf("item_tag where node_id = " + report)).isEqualTo(2);
  }

  @Test
  @DisplayName("a purge of items that share a tag with a live item leaves that tag, and removes the others")
  void aPurgeOfAFolderLeavesTheTagsALiveItemCarries() {
    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'old.pdf')");
    long old = fixtures.idOf(ACME, "old.pdf");
    set(old, "Paid");
    set(old, "Old");
    set(archive, "Shelf");
    fixtures.trash(archive);

    fixtures.run("delete from purgeable_item where node_id = " + archive);

    assertThat(fixtures.rowsOf("node where node_id in (%d, %d)".formatted(archive, old))).isZero();
    assertThat(fixtures.rowsOf("tag where name in ('Old', 'Shelf')")).isZero();
    assertThat(tagsOf(report)).containsExactly("Paid", "Urgent");
  }

  @Test
  @DisplayName("a tag set and removed is recorded each time, under the caller and the trace of the request")
  void aTagSetAndRemovedIsRecordedUnderTheCaller() {
    fixtures.forgetRecordedChanges();

    client.mutateWith(alice()).post().uri(tagsPath(archive))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("name", "Filed"))
        .exchange()
        .expectStatus().isOk();

    String filedTagPath = tagsPath(archive) + "/" + idOfTag(archive, "Filed");
    client.mutateWith(alice()).delete().uri(filedTagPath)
        .header("traceparent", ClientTrace.TRACEPARENT)
        .exchange()
        .expectStatus().isNoContent();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsExactly("tag", "tag");
          assertThat(recordedChanges).extracting(RecordedChange::action).containsExactly("create", "delete");
          assertThat(recordedChanges).extracting(RecordedChange::actor).containsOnly(ALICE);
          assertThat(recordedChanges).extracting(RecordedChange::requestId).containsOnly(ClientTrace.TRACE_ID);
          assertThat(recordedChanges).extracting(RecordedChange::itemId).containsOnly(archive);
          assertThat(recordedChanges.getFirst().changes()).isEqualTo(json("""
              {"name": {"new": "Filed"}}
              """));
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a replacement is recorded once for each tag it removes or adds, not for one kept")
  void aReplacementIsRecordedForEachTagItChanges() {
    fixtures.forgetRecordedChanges();

    client.mutateWith(alice()).put().uri(tagsPath(report))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("tags", List.of("Paid", "Filed")))
        .exchange()
        .expectStatus().isOk();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::action).containsExactly("delete", "create");
          assertThat(recordedChanges).extracting(RecordedChange::changes).containsExactly(
              json("""
                  {"name": {"old": "Urgent"}}
                  """),
              json("""
                  {"name": {"new": "Filed"}}
                  """));
        })
        .verifyComplete();
  }

  private long copyOfTheReportByAlice() {
    Item copy = client.mutateWith(alice()).post().uri(copiesPath(report))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("parentId", wireIdOf(archive)))
        .exchange()
        .expectStatus().isCreated()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    return WireIdentifiers.storedIdOf(Objects.requireNonNull(copy).getId());
  }

  private void set(long itemId, String name) {
    client.mutateWith(acmeMember()).post().uri(tagsPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("name", name))
        .exchange()
        .expectStatus().isOk();
  }

  private List<String> tagsOf(long itemId) {
    List<String> names = new ArrayList<>();

    for (CompanyTag tag : bodyAt(client, tagsPath(itemId), acmeMember(), ItemTags.class).getTags()) {
      names.add(tag.getName());
    }

    return names;
  }

  private String idOfTag(long itemId, String name) {
    for (CompanyTag tag : bodyAt(client, tagsPath(itemId), acmeMember(), ItemTags.class).getTags()) {
      if (tag.getName().equals(name)) {
        return tag.getId();
      }
    }

    throw new AssertionError("the item has no tag " + name);
  }
}

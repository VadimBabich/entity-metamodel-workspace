package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.ListingRequests.MERGE_PATCH;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.policiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.tagsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

@WorkspaceIntegrationTest
@DisplayName("Tag changes, renames, moves, policy replacements and purges of one company at once")
class ConcurrentWritesIT {

  // Few enough that the last request in the queue for the company's tags is answered in time.
  private static final int FILES = 4;
  private static final int ROUNDS = 2;
  private static final int MOST_TAGS_OF_AN_ITEM = 5;
  private static final int MOST_TAGS_OF_A_COMPANY = 12;
  private static final String EVERYONE_MAY_DELETE = "{\"policies\": [{\"attributes\": {}, \"level\": \"DELETE\"}]}";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  // Not boundedElastic: on four processors the waiting clients take all its threads, and the database driver needs one.
  private final Scheduler clientThreads =
      Schedulers.fromExecutorService(Executors.newVirtualThreadPerTaskExecutor());

  private long inbox;
  private long archive;
  private final List<Long> files = new ArrayList<>();

  // The default policy gives everyone delete, so the caller may make every request.
  @BeforeEach
  void seedTwoFoldersOfFiles() {
    files.clear();
    inbox = fixtures.seedAcmeWithFolder("Inbox");
    fixtures.insertChildren(fixtures.rootOf(ACME), "kind_rank, name", "(0, 'Archive')");
    archive = fixtures.idOf(ACME, "Archive");

    for (int number = 0; number < FILES; number++) {
      String name = "file-" + number;

      fixtures.insertChildren(inbox, "kind_rank, name", "(1, '%s')".formatted(name));
      files.add(fixtures.idOf(ACME, name));
    }
  }

  @AfterEach
  void endClientThreads() {
    clientThreads.dispose();
  }

  @RepeatedTest(3)
  @DisplayName("none fails on the server, no item or company holds more tags than it may, and no tag is left unused")
  void noneFailsAndTheLimitsHold() {
    List<Mono<HttpStatus>> requests = new ArrayList<>();

    for (int round = 0; round < ROUNDS; round++) {
      requests.addAll(requestsOfRound(round));
    }

    expectAnswerThat(Flux.merge(requests).collectList(), statuses -> {
      assertThat(statuses).noneMatch(HttpStatus::is5xxServerError);
      assertThat(statuses).filteredOn(HttpStatus::is2xxSuccessful).hasSizeGreaterThan(statuses.size() / 2);
    });

    assertThat(fixtures.rowsOf("tag")).isLessThanOrEqualTo(MOST_TAGS_OF_A_COMPANY);
    assertThat(mostTagsOnOneItem()).isLessThanOrEqualTo(MOST_TAGS_OF_AN_ITEM);
    assertThat(fixtures.rowsOf("""
        tag where not exists (
          select 1 from item_tag link where link.company_id = tag.company_id and link.tag_id = tag.tag_id)
        """)).isZero();
  }

  private List<Mono<HttpStatus>> requestsOfRound(int round) {
    List<Mono<HttpStatus>> requests = new ArrayList<>();

    for (int number = 0; number < FILES; number++) {
      long file = files.get(number);

      requests.add(answered(tagSetOn(file, "shared " + round)));
      requests.add(answered(tagSetOn(file, "own %d of %d".formatted(round, number))));
      requests.add(answered(tagsReplacedOn(file, "shared " + round, "replaced " + round)));
      requests.add(answered(renamed(file, "renamed-%d-%d".formatted(round, number))));
      requests.add(answered(movedTo(file, folderOfRound(round))));
    }

    requests.add(answered(tagSetOn(inbox, "folder " + round)));
    requests.add(answered(policiesReplacedOn(inbox)));
    requests.add(answered(trashedAndPurged(files.get(round))));

    return requests;
  }

  private long folderOfRound(int round) {
    if (round % 2 == 0) {
      return archive;
    }

    return inbox;
  }

  private long mostTagsOnOneItem() {
    return fixtures.longSelectedBy("""
        select coalesce(max(tags), 0) from (select count(*) as tags from item_tag group by node_id) counted
        """, Map.of());
  }

  private Mono<HttpStatus> answered(WebTestClient.RequestHeadersSpec<?> request) {
    return Mono.fromCallable(() -> statusOf(request.exchange()))
        .subscribeOn(clientThreads);
  }

  private Mono<HttpStatus> answered(List<WebTestClient.RequestHeadersSpec<?>> requestsInTurn) {
    return Mono.fromCallable(() -> lastStatusOf(requestsInTurn))
        .subscribeOn(clientThreads);
  }

  // Stops at a server error, which a later answer would hide.
  private static HttpStatus lastStatusOf(List<WebTestClient.RequestHeadersSpec<?>> requestsInTurn) {
    HttpStatus lastStatus = HttpStatus.OK;

    for (WebTestClient.RequestHeadersSpec<?> request : requestsInTurn) {
      lastStatus = statusOf(request.exchange());

      if (lastStatus.is5xxServerError()) {
        return lastStatus;
      }
    }

    return lastStatus;
  }

  private WebTestClient.RequestHeadersSpec<?> tagSetOn(long itemId, String name) {
    return client.mutateWith(acmeMember()).post().uri(tagsPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("name", name));
  }

  private WebTestClient.RequestHeadersSpec<?> tagsReplacedOn(long itemId, String... names) {
    return client.mutateWith(acmeMember()).put().uri(tagsPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("tags", List.of(names)));
  }

  private WebTestClient.RequestHeadersSpec<?> renamed(long itemId, String name) {
    return client.mutateWith(acmeMember()).patch().uri(itemPath(itemId))
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("name", name));
  }

  private WebTestClient.RequestHeadersSpec<?> movedTo(long itemId, long folderId) {
    return client.mutateWith(acmeMember()).patch().uri(itemPath(itemId))
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("parentId", wireIdOf(folderId)));
  }

  private WebTestClient.RequestHeadersSpec<?> policiesReplacedOn(long itemId) {
    return client.mutateWith(acmeMember()).put().uri(policiesPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(EVERYONE_MAY_DELETE);
  }

  private List<WebTestClient.RequestHeadersSpec<?>> trashedAndPurged(long itemId) {
    return List.of(
        client.mutateWith(acmeMember()).delete().uri(itemPath(itemId)),
        client.mutateWith(acmeMember()).delete().uri(trashedItemPath(itemId)));
  }
}

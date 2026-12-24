package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.domain.UnusedBlob;
import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.store.ContentStore;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Bytes are deleted once no version uses them")
class ContentPurgeIT {

  private static final byte[] CONTENT = "bytes several files share".getBytes(StandardCharsets.UTF_8);
  private static final int ROUNDS = 12;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  @Autowired
  ContentPurgeSchedule schedule;

  @Autowired
  BlobRepository blobs;

  @Autowired
  TransactionalOperator transactions;

  private long projects;
  private long file;
  private Set<String> keysBefore;

  @BeforeEach
  void uploadAFile() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    keysBefore = storedObjects.keys();
    file = uploaded("original.txt");
  }

  @Test
  void theBytesOfAPurgedFileGoWithTheNextRun() {
    unusedBytesDeleted();
    assertThat(addedKeys()).as("bytes in use").hasSize(1);

    purge(file);
    assertThat(addedKeys()).as("before the run").hasSize(1);

    unusedBytesDeleted();
    assertThat(addedKeys()).isEmpty();
    assertThat(fixtures.rowsOf("blob")).isZero();
  }

  @Test
  void bytesACopyUsesStayUntilTheCopyIsPurgedToo() {
    long copy = copied(file);

    purge(file);
    unusedBytesDeleted();

    client.mutateWith(alice()).get().uri(contentPath(copy)).exchange()
        .expectStatus().isOk()
        .expectBody(byte[].class).isEqualTo(CONTENT);

    purge(copy);
    unusedBytesDeleted();
    assertThat(addedKeys()).isEmpty();
  }

  @Test
  void theBytesOfEveryCompanyGo() {
    fixtures.insertGlobex();
    fixtures.run("insert into blob (company_id, storage_key, released_at) values (2, '2/unused', now())");

    unusedBytesDeleted();

    assertThat(fixtures.rowsOf("blob where company_id = 2")).isZero();
  }

  @Test
  @DisplayName("when the store does not delete, the row stays, so the next run finds the bytes again")
  void theRowStaysWhenTheStoreDoesNotDelete() {
    purge(file);

    ContentStore failingStore = mock(ContentStore.class);
    when(failingStore.delete(anyString())).thenReturn(Mono.error(new IllegalStateException("the store is away")));

    BlobSweepService sweep = new BlobSweepService(blobs, failingStore);
    Mono<Boolean> removal = sweep.unusedIn(1)
        .map(List::getFirst)
        .flatMap(sweep::remove)
        .as(transactions::transactional)
        .contextWrite(new ActingParty(1, "test")::actingIn);

    StepVerifier.create(removal).verifyErrorMessage("the store is away");
    assertThat(fixtures.rowsOf("unused_blob")).isOne();

    unusedBytesDeleted();
    assertThat(addedKeys()).isEmpty();
  }

  @Test
  @DisplayName("bytes a copy took in use after the run listed them stay")
  void bytesTakenInUseAfterTheListingStay() {
    BlobSweepService sweep = new BlobSweepService(blobs, mock(ContentStore.class));
    String storageKey = addedKeys().iterator().next();
    long blobId = fixtures.longSelectedBy(
        "select blob_id from blob where storage_key = :key", Map.of("key", storageKey));

    Mono<Boolean> removal = sweep.remove(new UnusedBlob(blobId, 1L, storageKey))
        .as(transactions::transactional)
        .contextWrite(new ActingParty(1, "test")::actingIn);

    StepVerifier.create(removal).verifyError();
    assertThat(addedKeys()).hasSize(1);
  }

  @Test
  @DisplayName("while copies, purges and runs race for one file's bytes, no version ever loses its own")
  void racingCopiesAndPurgesLoseNoBytes() throws Exception {
    List<Long> sources = new ArrayList<>(List.of(file));

    try (ExecutorService callers = Executors.newFixedThreadPool(3)) {
      for (int round = 0; round < ROUNDS; round++) {
        long source = sources.getLast();
        String copyName = "copy-%d.txt".formatted(round);

        Future<HttpStatus> copying = callers.submit(() -> statusOf(copyOf(source, copyName)));
        Future<HttpStatus> purging = callers.submit(purgeOf(source));
        Future<?> running = callers.submit(this::unusedBytesDeleted);

        assertThat(copying.get()).isIn(HttpStatus.CREATED, HttpStatus.NOT_FOUND);
        assertThat(purging.get()).isIn(HttpStatus.NO_CONTENT, HttpStatus.ACCEPTED);
        running.get();

        if (copying.get() == HttpStatus.CREATED) {
          sources.add(fixtures.idOf(ACME, copyName));
        } else {
          sources.add(uploaded("again-%d.txt".formatted(round)));
        }

        client.mutateWith(alice()).get().uri(contentPath(sources.getLast())).exchange()
            .expectStatus().isOk()
            .expectBody(byte[].class).isEqualTo(CONTENT);
      }
    }

    unusedBytesDeleted();
    assertThat((long) addedKeys().size()).isEqualTo(fixtures.rowsOf("blob")).isOne();
  }

  private void unusedBytesDeleted() {
    StepVerifier.create(schedule.deleteUnusedBytes()).verifyComplete();
  }

  private Set<String> addedKeys() {
    Set<String> addedKeys = new HashSet<>(storedObjects.keys());
    addedKeys.removeAll(keysBefore);

    return addedKeys;
  }

  private long uploaded(String name) {
    WebTestClient.ResponseSpec upload = client.mutateWith(alice()).post()
        .uri(filesPath(projects) + "?name=" + name)
        .bodyValue(CONTENT)
        .exchange();

    return idIn(upload);
  }

  private long copied(long source) {
    return idIn(copyOf(source, "copy.txt"));
  }

  private WebTestClient.ResponseSpec copyOf(long source, String name) {
    return client.mutateWith(alice()).post().uri(copiesPath(source))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("parentId", wireIdOf(projects), "name", name))
        .exchange();
  }

  private static long idIn(WebTestClient.ResponseSpec response) {
    Item item = response.expectStatus().isCreated().expectBody(Item.class).returnResult().getResponseBody();

    return WireIdentifiers.storedIdOf(Objects.requireNonNull(item).getId());
  }

  private Callable<HttpStatus> purgeOf(long itemId) {
    return () -> {
      trash(itemId);

      WebTestClient.ResponseSpec purge = client.mutateWith(alice()).delete()
          .uri(trashedItemPath(itemId))
          .exchange();

      return statusOf(purge);
    };
  }

  private void purge(long itemId) {
    trash(itemId);
    client.mutateWith(alice()).delete().uri(trashedItemPath(itemId)).exchange().expectStatus().isNoContent();
  }

  private void trash(long itemId) {
    client.mutateWith(alice()).delete().uri(itemPath(itemId)).exchange().expectStatus().isNoContent();
  }
}

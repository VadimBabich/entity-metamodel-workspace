package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.QUOTA_EXCEEDED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("A write that would pass a storage limit")
class StorageQuotaIT {

  private static final byte[] NOTES = "Meeting at noon".getBytes(StandardCharsets.UTF_8);
  private static final long ACME_ID = 1;
  private static final long BYTES_OF_ANOTHER = 100;
  private static final long BYTES_OF_ALICE = 50;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  private long projects;
  private long archive;
  private long report;
  private Set<String> keysBefore;

  @BeforeEach
  void seedAFileWithAVersionByAnotherAndOneByAlice() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.txt'), (0, 'Archive')");
    report = fixtures.idOf(ACME, "report.txt");
    archive = fixtures.idOf(ACME, "Archive");
    fixtures.writeVersion(report, "acme/report/1", BYTES_OF_ANOTHER, "2026-12-01T10:00:00Z");
    fixtures.run(versionBy(ALICE, report, BYTES_OF_ALICE));
    keysBefore = storedObjects.keys();
  }

  @ParameterizedTest
  @EnumSource
  @DisplayName("an upload whose limit is used up before its commit is refused, and its bytes go")
  void anUploadRefusedAtItsCommitLeavesNothing(Counter counter) {
    expectRefusedOnceTheLimitIsLowered(counter, NOTES.length, () -> refusalOf(upload()));

    expectNothingAdded();
  }

  @ParameterizedTest
  @EnumSource
  @DisplayName("a new version whose limit is used up before its commit is refused, and its bytes go")
  void aNewVersionRefusedAtItsCommitLeavesNothing(Counter counter) {
    expectRefusedOnceTheLimitIsLowered(counter, NOTES.length, () -> refusalOf(newVersion()));

    expectNothingAdded();
  }

  @ParameterizedTest
  @EnumSource
  @DisplayName("a copy whose limit is used up before its commit is refused, and its source stays as it was")
  void aCopyRefusedAtItsCommitLeavesNothing(Counter counter) {
    expectRefusedOnceTheLimitIsLowered(counter, BYTES_OF_ALICE, () -> refusalOf(copy()));

    expectNothingAdded();
  }

  @Test
  @DisplayName("is refused with a limit below the usage, while reads and deletes go on")
  void isRefusedWithALimitBelowTheUsageWhileReadsAndDeletesGoOn() {
    upload().expectStatus().isCreated();

    long notes = fixtures.idOf(ACME, "notes.txt");
    long usedByAlice = BYTES_OF_ALICE + NOTES.length;

    fixtures.limitUserStorage(ACME_ID, ALICE, 1);

    assertThat(refusalOf(newVersion()))
        .isEqualTo(new Refusal(403, QUOTA_EXCEEDED, "user", 1L, usedByAlice, (long) NOTES.length));
    client.mutateWith(alice()).get().uri(contentPath(notes)).exchange()
        .expectStatus().isOk()
        .expectBody(byte[].class).isEqualTo(NOTES);
    client.mutateWith(alice()).delete().uri(itemPath(notes)).exchange().expectStatus().isNoContent();
    client.mutateWith(alice()).delete().uri(trashedItemPath(notes)).exchange().expectStatus().isNoContent();
  }

  @Test
  @DisplayName("into a folder hidden from the caller is not found, whatever is left of the limit")
  void intoAHiddenFolderIsNotFound() {
    fixtures.limitUserStorage(ACME_ID, ALICE, 0);
    fixtures.writePolicy(projects, EVERYONE, LEVEL_NONE);

    expectProblem(upload(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  // The write waits for the counter's row at its own commit, so no earlier check can refuse it.
  private void expectRefusedOnceTheLimitIsLowered(
      Counter counter, long requestedBytes, Callable<Refusal> blockingWrite) {
    Refusal expectedRefusal =
        new Refusal(403, QUOTA_EXCEEDED, counter.scope, counter.usedBytes, counter.usedBytes, requestedBytes);

    Mono<Refusal> refusal = fixtures.answeredOnceTheOtherCommitted(counter.limitLoweredToTheUsage, blockingWrite);

    expectAnswer(refusal, expectedRefusal);
  }

  private void expectNothingAdded() {
    assertThat(fixtures.rowsOf("node where parent_id in (%d, %d)".formatted(projects, archive))).isEqualTo(2);
    assertThat(fixtures.rowsOf("version")).isEqualTo(2);
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
    assertThat(storedObjects.keys()).isEqualTo(keysBefore);
  }

  private WebTestClient.ResponseSpec upload() {
    return client.mutateWith(alice()).post().uri(filesPath(projects) + "?name=notes.txt").bodyValue(NOTES).exchange();
  }

  private WebTestClient.ResponseSpec newVersion() {
    return client.mutateWith(alice()).put().uri(contentPath(report)).bodyValue(NOTES).exchange();
  }

  private WebTestClient.ResponseSpec copy() {
    return client.mutateWith(alice()).post().uri(copiesPath(report))
        .bodyValue(Map.of("parentId", wireIdOf(archive)))
        .exchange();
  }

  private static Refusal refusalOf(WebTestClient.ResponseSpec response) {
    Refusal refusal = response.expectBody(Refusal.class).returnResult().getResponseBody();

    assertThat(refusal).isNotNull();

    return refusal;
  }

  private enum Counter {
    COMPANY("company", BYTES_OF_ANOTHER + BYTES_OF_ALICE,
        "update company_storage set limit_bytes = used_bytes where company_id = 1"),
    USER("user", BYTES_OF_ALICE,
        "update user_storage set limit_bytes = used_bytes where company_id = 1 and sub = '" + ALICE + "'");

    private final String scope;
    private final long usedBytes;
    private final String limitLoweredToTheUsage;

    Counter(String scope, long usedBytes, String limitLoweredToTheUsage) {
      this.scope = scope;
      this.usedBytes = usedBytes;
      this.limitLoweredToTheUsage = limitLoweredToTheUsage;
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  private record Refusal(
      int status,
      String type,
      @Nullable String scope,
      @Nullable Long limitBytes,
      @Nullable Long usedBytes,
      @Nullable Long requestedBytes) {
  }
}

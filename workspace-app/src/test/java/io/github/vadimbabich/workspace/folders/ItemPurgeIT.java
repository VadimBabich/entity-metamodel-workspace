package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_DELETE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.ListingRequests.TRASH;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.operationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Operation;
import io.github.vadimbabich.workspace.contract.model.OperationKind;
import io.github.vadimbabich.workspace.contract.model.OperationState;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Removing a trashed item for good")
class ItemPurgeIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long report;
  private long empty;
  private long archive;
  private long old;
  private long kept;

  @BeforeEach
  void seedATrashedFileAnEmptyTrashedFolderAndATrashedFolderWithContent() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", """
        (1, 'report.pdf'), (0, 'Empty'), (0, 'Archive'), (1, 'live.txt')
        """);
    report = fixtures.idOf(ACME, "report.pdf");
    empty = fixtures.idOf(ACME, "Empty");
    archive = fixtures.idOf(ACME, "Archive");

    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'old.txt'), (1, 'kept.txt')");
    old = fixtures.idOf(ACME, "old.txt");
    kept = fixtures.idOf(ACME, "kept.txt");

    fixtures.trash(old);
    fixtures.trash(archive);
    fixtures.trash(report);
    fixtures.trash(empty);
  }

  @Test
  @DisplayName("a purged file is gone with its versions and its policies, and leaves the trash listing")
  void aPurgedFileIsGoneWithItsVersionsAndPolicies() {
    fixtures.writeVersion(report, "acme/report/1", 10, "2026-01-01T12:00:00Z");
    fixtures.writePolicy(report, EVERYONE, LEVEL_DELETE);

    purgeOf(report, alice())
        .expectStatus().isNoContent()
        .expectBody().isEmpty();

    assertThat(fixtures.rowsOf("node where node_id = " + report)).isZero();
    assertThat(fixtures.rowsOf("version where node_id = " + report)).isZero();
    assertThat(fixtures.rowsOf("acl.access_policy where node_id = " + report)).isZero();
    assertThat(namesWalking(client, TRASH, alice())).containsExactly("Archive", "Empty");
  }

  @Test
  @DisplayName("a trashed folder holding nothing is purged as a file is")
  void aFolderHoldingNothingIsPurgedAsAFileIs() {
    purgeOf(empty, alice()).expectStatus().isNoContent();

    assertThat(fixtures.rowsOf("node where node_id = " + empty)).isZero();
  }

  @Test
  @DisplayName("an empty folder filled and trashed again while its purge is being judged stays with what it now holds")
  void aFolderFilledAndTrashedAgainWhileItsPurgeIsJudgedStays() {
    String filledAndTrashedAgain = """
        do $$
        begin
          lock table acl.access_policy in access exclusive mode;
          insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
          values (1, %1$d, 1, 'added-meanwhile.txt', 'seed', 'seed');
          update node set deleted_at = now() + interval '1 second' where node_id = %1$d;
        end
        $$
        """.formatted(empty);

    Mono<HttpStatus> purgeStatus = fixtures.answeredOnceTheOtherCommitted(
        filledAndTrashedAgain, () -> statusOf(purgeOf(empty, alice())));

    expectAnswer(purgeStatus, HttpStatus.NOT_FOUND);

    assertThat(fixtures.rowsOf("node where name in ('Empty', 'added-meanwhile.txt')")).isEqualTo(2);
  }

  @Test
  @DisplayName("a folder holding items is not removed yet: the answer is 202 with a pending operation to read")
  void aFolderHoldingItemsIsAcceptedAndNotRemovedYet() {
    EntityExchangeResult<Operation> acceptance = purgeOf(archive, alice())
        .expectStatus().isAccepted()
        .expectHeader().contentType(MediaType.APPLICATION_JSON)
        .expectBody(Operation.class)
        .returnResult();
    Operation accepted = Objects.requireNonNull(acceptance.getResponseBody());

    assertThat(accepted.getKind()).isEqualTo(OperationKind.PURGE);
    assertThat(accepted.getState()).isEqualTo(OperationState.PENDING);
    assertThat(accepted.getItemId()).isEqualTo(wireIdOf(archive));
    assertThat(accepted.getCreatedAt()).isNotNull();
    assertThat(accepted.getFinishedAt()).isNull();
    assertThat(acceptance.getResponseHeaders().getLocation()).hasPath(operationPath(accepted.getId()));
    assertThat(fixtures.rowsOf("node where node_id in (%d, %d, %d)".formatted(archive, old, kept))).isEqualTo(3);
  }

  @Test
  @DisplayName("a folder whose only item was trashed on its own still holds it, so its purge is accepted for later")
  void aFolderHoldingOnlyAnItemTrashedOnItsOwnIsAcceptedForLater() {
    fixtures.insertChildren(empty, "kind_rank, name", "(1, 'trashed-inside.txt')");
    fixtures.trash(fixtures.idOf(ACME, "trashed-inside.txt"));

    purgeOf(empty, alice()).expectStatus().isAccepted();
  }

  @Test
  @DisplayName("a live item, one hidden if live, one below a trashed folder, the root and an absent id answer alike")
  void whatIsNotInTheCallersTrashAnswersLikeAnAbsentId() {
    long live = fixtures.idOf(ACME, "live.txt");
    long root = fixtures.rootOf(ACME);
    fixtures.writePolicy(report, EVERYONE, LEVEL_NONE);

    for (long notInTheCallersTrash : List.of(live, report, old, root, 999_999L)) {
      expectProblem(purgeOf(notInTheCallersTrash, alice()), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }

    assertThat(fixtures.rowsOf("node where node_id in (%d, %d, %d)".formatted(live, report, old))).isEqualTo(3);
  }

  @Test
  @DisplayName("a trashed item of another company answers like an absent id and stays")
  void aTrashedItemOfAnotherCompanyAnswersLikeAnAbsentId() {
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, created_by, owner, kind_rank, name, deleted_at)
        values (2, %d, 'seed', 'seed', 0, 'globex-trashed', now())
        """.formatted(fixtures.rootOf(GLOBEX)));
    long ofAnotherCompany = fixtures.idOf(GLOBEX, "globex-trashed");

    expectProblem(purgeOf(ofAnotherCompany, alice()), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);

    assertThat(fixtures.rowsOf("node where node_id = " + ofAnotherCompany)).isEqualTo(1);
  }

  @Test
  @DisplayName("an item the caller may write to but not delete stays in the trash")
  void anItemTheCallerMayNotDeleteStaysInTheTrash() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_WRITE);

    expectProblem(purgeOf(report, alice()), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.rowsOf("node where node_id = " + report)).isEqualTo(1);
  }

  @Test
  @DisplayName("one item inside that went to the trash with the folder and that the caller may not delete refuses it")
  void oneItemInsideTheCallerMayNotDeleteRefusesTheFolder() {
    fixtures.writePolicy(kept, EVERYONE, LEVEL_WRITE);

    expectProblem(purgeOf(archive, alice()), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.rowsOf("operation")).isZero();
  }

  @Test
  @DisplayName("an item inside that was trashed on its own does not count toward what the caller must hold")
  void anItemInsideTrashedOnItsOwnDoesNotCount() {
    fixtures.writePolicy(old, EVERYONE, LEVEL_WRITE);

    purgeOf(archive, alice()).expectStatus().isAccepted();
  }

  @Test
  @DisplayName("a token without the delete role is refused whatever the caller holds on the item")
  void aTokenWithoutTheDeleteRoleIsRefused() {
    JwtMutator withoutTheDeleteRole = holdingOnly(alice(), "list", "read", "write");

    expectProblem(purgeOf(report, withoutTheDeleteRole), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(fixtures.rowsOf("node where node_id = " + report)).isEqualTo(1);
  }

  @Test
  @DisplayName("the removal is recorded in the audit trail under the caller, with what the item was")
  void theRemovalIsRecordedUnderTheCaller() {
    fixtures.forgetRecordedChanges();

    purgeOf(report, alice()).expectStatus().isNoContent();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).hasSize(1);

          RecordedChange removal = recordedChanges.getFirst();
          assertThat(removal.actor()).isEqualTo(ALICE);
          assertThat(removal.action()).isEqualTo("delete");
          assertThat(removal.itemId()).isEqualTo(report);
          assertThat(removal.changes().path("name"))
              .isEqualTo(json("{\"old\": \"report.pdf\", \"new\": null}"));
        })
        .verifyComplete();
  }

  private WebTestClient.ResponseSpec purgeOf(long itemId, JwtMutator caller) {
    return client.mutateWith(caller).delete().uri(trashedItemPath(itemId)).exchange();
  }
}

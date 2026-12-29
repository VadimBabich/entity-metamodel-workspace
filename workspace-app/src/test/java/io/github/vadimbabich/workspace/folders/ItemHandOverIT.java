package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.rowHeldAsAnUpdateHoldsIt;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.ownerPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.NEW_OWNER_UNSUITABLE;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.DEFAULT_SUBJECT;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static io.github.vadimbabich.workspace.support.TestCallers.standingIn;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WorkspaceIntegrationTest
@DisplayName("Handing an item to another owner")
class ItemHandOverIT {

  private static final String BOB = "sub-bob";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long report;

  // The company's default policy gives everyone delete.
  @BeforeEach
  void seedAFileWhoseOwnerIsInactive() {
    long projects = fixtures.seedAcmeWithFolder("Projects");

    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf')");
    report = fixtures.idOf(ACME, "report.pdf");
    fixtures.ownedBy(report, HEIDI);
    fixtures.markInactive(HEIDI);
    signedIn(acmeMember());
  }

  @Test
  @DisplayName("a stand-in hands an inactive owner's item to a named user, who owns it; its creator stays")
  void aStandInHandsAnInactiveOwnersItemToANamedUser() {
    handOverBy(standingIn(alice()), report, DEFAULT_SUBJECT).expectStatus().isNoContent();

    assertThat(fixtures.rowsOf("node where node_id = %d and owner = '%s' and created_by = 'seed'"
        .formatted(report, DEFAULT_SUBJECT))).isOne();
    assertThat(mayAssign(report, acmeMember())).isTrue();
    assertThat(mayAssign(report, standingIn(alice()))).isFalse();
  }

  @Test
  @DisplayName("the hand-over is recorded once, as a change of the owner under the stand-in's subject")
  void theHandOverIsRecordedOnce() {
    fixtures.forgetRecordedChanges();

    handOverBy(standingIn(alice()), report, DEFAULT_SUBJECT).expectStatus().isNoContent();

    assertThat(fixtures.rowsOf("audit.record where item_id = %d".formatted(report))).isOne();
    assertThat(fixtures.rowsOf("""
        audit.record where item_id = %d and action = 'update' and actor = '%s' and changes ? 'owner'
        """.formatted(report, ALICE))).isOne();
  }

  @Test
  @DisplayName("the item's policies stay: a former owner who is active again holds what one that names them gives, "
      + "and sets none")
  void theItemsPoliciesStay() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_NONE);
    fixtures.writePolicy(report, attributesOf(HEIDI), LEVEL_WRITE);

    handOverBy(standingIn(alice()), report, DEFAULT_SUBJECT).expectStatus().isNoContent();
    fixtures.run("delete from inactive_user");

    assertThat(fixtures.rowsOf("acl.access_policy where node_id = " + report)).isEqualTo(2);
    Item asTheFormerOwner = bodyAt(client, itemPath(report), heidi(), Item.class);
    assertThat(asTheFormerOwner.getCapabilities().getWrite()).isTrue();
    assertThat(asTheFormerOwner.getCapabilities().getDelete()).isFalse();
    assertThat(asTheFormerOwner.getCapabilities().getAssign()).isFalse();
  }

  @Test
  @DisplayName("nobody hands over an item whose owner is active, the stand-in included")
  void nobodyHandsOverAnItemWhoseOwnerIsActive() {
    fixtures.run("delete from inactive_user");

    expectProblem(handOverBy(standingIn(alice()), report, DEFAULT_SUBJECT), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(handOverBy(heidi(), report, DEFAULT_SUBJECT), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(isOwnedBy(report, HEIDI)).isTrue();
  }

  @Test
  @DisplayName("a caller without the stand-in role hands over nothing, whatever a policy gives them")
  void aCallerWithoutTheStandInRoleHandsOverNothing() {
    fixtures.writePolicy(report, attributesOf(ALICE), FixtureDatabase.LEVEL_ASSIGN);

    expectProblem(handOverBy(alice(), report, DEFAULT_SUBJECT), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(isOwnedBy(report, HEIDI)).isTrue();
  }

  @Test
  @DisplayName("an active owner who then works in another company keeps the item")
  void anActiveOwnerWhoThenWorksInAnotherCompanyKeepsTheItem() {
    fixtures.run("delete from inactive_user");
    seedGlobex();
    signedIn(heidi());
    signedIn(memberOf(GLOBEX, HEIDI));

    expectProblem(handOverBy(standingIn(alice()), report, DEFAULT_SUBJECT), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(isOwnedBy(report, HEIDI)).isTrue();
  }

  @Test
  @DisplayName("a member of two companies can be made the owner in either")
  void aMemberOfTwoCompaniesCanBeMadeTheOwnerInEither() {
    seedGlobex();
    long globexFolder = folderOfGlobexOwnedByHeidi();
    fixtures.run("insert into inactive_user (company_id, sub, marked_by) values (%d, '%s', 'administrator')"
        .formatted(fixtures.companyIdOf(GLOBEX), HEIDI));
    signedIn(memberOf(ACME, BOB));
    signedIn(memberOf(GLOBEX, BOB));

    handOverBy(standingIn(alice()), report, BOB).expectStatus().isNoContent();
    handOverBy(standingIn(memberOf(GLOBEX, ALICE)), globexFolder, BOB).expectStatus().isNoContent();

    assertThat(isOwnedBy(report, BOB)).isTrue();
    assertThat(isOwnedBy(globexFolder, BOB)).isTrue();
  }

  @Test
  @DisplayName("a new owner who never used the service, is inactive or is a user of another company is refused")
  void aNewOwnerWhoIsNoActiveUserOfTheCompanyIsRefused() {
    seedGlobex();
    signedIn(memberOf(GLOBEX, BOB));
    signedIn(memberOf(ACME, "sub-carol"));
    fixtures.markInactive("sub-carol");

    for (String unsuitableOwner : new String[] {"sub-nobody", HEIDI, "sub-carol", BOB}) {
      expectProblem(handOverBy(standingIn(alice()), report, unsuitableOwner),
          HttpStatus.UNPROCESSABLE_CONTENT, NEW_OWNER_UNSUITABLE);
    }

    assertThat(isOwnedBy(report, HEIDI)).isTrue();
  }

  @Test
  @DisplayName("an item the caller may not see, a trashed one and one that does not exist are not found")
  void anItemTheCallerMayNotSeeOrThatIsGoneIsNotFound() {
    long hidden = fixtures.seedAcmeWithFolder("Hidden");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.insertChildren(hidden, "kind_rank, name", "(1, 'secret.pdf'), (1, 'old.pdf')");
    long secret = fixtures.idOf(ACME, "secret.pdf");
    long trashed = fixtures.idOf(ACME, "old.pdf");
    fixtures.writePolicy(trashed, EVERYONE, FixtureDatabase.LEVEL_DELETE);
    fixtures.trash(trashed);
    signedIn(acmeMember());

    for (long unreachable : new long[] {secret, trashed, 999_999L}) {
      expectProblem(handOverBy(standingIn(alice()), unreachable, DEFAULT_SUBJECT), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }
  }

  @Test
  @DisplayName("an owner made active while the hand-over waits for the item's row keeps the item")
  void anOwnerMadeActiveWhileTheHandOverWaitsKeepsTheItem() {
    Mono<Void> ownerMadeActive = fixtures.sql("delete from inactive_user").then();

    Mono<HttpStatus> handOverStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(report),
        ownerMadeActive,
        () -> statusOf(handOverBy(standingIn(alice()), report, DEFAULT_SUBJECT)));

    expectAnswer(handOverStatus, HttpStatus.FORBIDDEN);
    assertThat(isOwnedBy(report, HEIDI)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "",
      "{}",
      "{\"subject\": null}",
      "{\"subject\": \"\"}",
      "{\"subject\": \"sub-default-caller\", \"note\": \"hers now\"}",
      "{\"subject\": \"sub-default-caller\""})
  void aBodyOffTheSchemaIsRefusedAndChangesNothing(String body) {
    expectProblem(handOverRequestBy(standingIn(alice()), report, body), HttpStatus.BAD_REQUEST, INVALID_REQUEST);

    assertThat(isOwnedBy(report, HEIDI)).isTrue();
  }

  private void seedGlobex() {
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy(GLOBEX);
  }

  private long folderOfGlobexOwnedByHeidi() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%1$d, %2$d, 0, 'Globex projects', 'seed', '%3$s')
        """.formatted(fixtures.companyIdOf(GLOBEX), fixtures.rootOf(GLOBEX), HEIDI));

    return fixtures.idOf(GLOBEX, "Globex projects");
  }

  private WebTestClient.ResponseSpec handOverBy(JwtMutator caller, long itemId, String newOwner) {
    return handOverRequestBy(caller, itemId, "{\"subject\": \"%s\"}".formatted(newOwner));
  }

  private WebTestClient.ResponseSpec handOverRequestBy(JwtMutator caller, long itemId, String body) {
    return client.mutateWith(caller).put().uri(ownerPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange();
  }

  private boolean mayAssign(long itemId, JwtMutator caller) {
    Item asTheCaller = bodyAt(client, itemPath(itemId), caller, Item.class);
    return asTheCaller.getCapabilities().getAssign();
  }

  private void signedIn(JwtMutator caller) {
    client.mutateWith(caller).get().uri("/api/v1/top-level-folders").exchange().expectStatus().isOk();
  }

  private boolean isOwnedBy(long itemId, String subject) {
    long ownedRows = fixtures.rowsOf("node where node_id = %d and owner = '%s'".formatted(itemId, subject));
    return ownedRows == 1;
  }
}

package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_ASSIGN;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_DELETE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.rowHeldAsAnUpdateHoldsIt;
import static io.github.vadimbabich.workspace.support.ListingRequests.A_TAG_OF_NO_ITEM;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_STATUS_CHANGES;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.policiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.tagAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.userStatusChange;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PRECONDITION_FAILED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.DEFAULT_SUBJECT;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeAdministrator;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.namedMemberOf;
import static io.github.vadimbabich.workspace.support.TestCallers.standingIn;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.AccessLevel;
import io.github.vadimbabich.workspace.contract.model.Capabilities;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemPolicies;
import io.github.vadimbabich.workspace.contract.model.ItemPolicy;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@WorkspaceIntegrationTest
@DisplayName("An item's policies")
class ItemPoliciesIT {

  private static final String FOR_EVERYONE = "{}";
  private static final int MOST_POLICIES_OF_AN_ITEM = 100;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;
  private long report;
  private long drafts;

  // The company's default policy gives everyone delete.
  @BeforeEach
  void seedAFolderHoldingAFileAndAFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");

    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Drafts')");
    report = fixtures.idOf(ACME, "report.pdf");
    drafts = fixtures.idOf(ACME, "Drafts");
  }

  @Test
  @DisplayName("an item without policies of its own has none to read, whatever the folder above sets")
  void anItemWithoutPoliciesOfItsOwnHasNoneToRead() {
    fixtures.ownedBy(projects, ALICE);
    fixtures.writePolicy(projects, EVERYONE, LEVEL_READ);

    assertThat(policiesOf(report, alice())).isEmpty();
  }

  @Test
  @DisplayName("policies no user set are read oldest first, without a setter")
  void policiesNoUserSetAreReadOldestFirstWithoutASetter() {
    fixtures.ownedBy(projects, ALICE);
    fixtures.writePolicy(projects, attributesOf(HEIDI), LEVEL_WRITE);
    fixtures.writePolicy(projects, EVERYONE, LEVEL_READ);

    List<ItemPolicy> policies = policiesOf(projects, alice());

    assertThat(policies).extracting(policy -> policy.getAttributes().getSubject()).containsExactly(HEIDI, null);
    assertThat(policies).extracting(ItemPolicy::getLevel).containsExactly(AccessLevel.WRITE, AccessLevel.READ);
    assertThat(policies).allSatisfy(policy -> {
      assertThat(policy.getSetBy()).isNull();
      assertThat(policy.getSetAt()).isNotNull();
    });
  }

  @Test
  @DisplayName("the owner sets policies, is named as their setter, and reads back what the replacement answered")
  void theOwnerSetsPoliciesAndReadsThemBack() {
    fixtures.ownedBy(projects, ALICE);
    JwtMutator namedAlice = namedMemberOf(ACME, ALICE, "Alice Liddell");

    List<ItemPolicy> answered = replaced(projects, namedAlice,
        policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "WRITE"));

    assertThat(answered).extracting(policy -> policy.getAttributes().getSubject()).containsExactly(null, HEIDI);
    assertThat(answered).extracting(ItemPolicy::getLevel).containsExactly(AccessLevel.READ, AccessLevel.WRITE);
    assertThat(answered).allSatisfy(policy -> {
      assertThat(policy.getSetBy().getSubject()).isEqualTo(ALICE);
      assertThat(policy.getSetBy().getDisplayName()).isEqualTo("Alice Liddell");
      assertThat(policy.getSetAt()).isNotNull();
    });
    assertThat(policiesOf(projects, namedAlice)).isEqualTo(answered);
  }

  @Test
  @DisplayName("a caller gets the highest level among the policies that match them, on the folder and inside it")
  void aCallerGetsTheHighestLevelAmongThePoliciesThatMatchThem() {
    fixtures.ownedBy(projects, ALICE);

    replaced(projects, alice(), policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "WRITE"));

    assertThat(capabilitiesOn(projects, heidi()).getWrite()).isTrue();
    assertThat(capabilitiesOn(projects, heidi()).getDelete()).isFalse();
    assertThat(capabilitiesOn(report, heidi()).getWrite()).isTrue();
    assertThat(capabilitiesOn(projects, acmeMember()).getRead()).isTrue();
    assertThat(capabilitiesOn(report, acmeMember()).getWrite()).isFalse();
  }

  @Test
  @DisplayName("an item's own policies replace its folder's, wider or narrower, for that item alone")
  void anItemsOwnPoliciesReplaceItsFoldersForThatItemAlone() {
    fixtures.ownedBy(projects, ALICE);
    fixtures.writePolicy(projects, EVERYONE, LEVEL_READ);

    replaced(report, alice(), policy(FOR_EVERYONE, "DELETE"));

    assertThat(capabilitiesOn(report, heidi()).getDelete()).isTrue();
    assertThat(capabilitiesOn(drafts, heidi()).getWrite()).isFalse();
  }

  @Test
  @DisplayName("an empty list removes the item's policies, and it takes its access from above again")
  void anEmptyListRemovesTheItemsPolicies() {
    fixtures.ownedBy(projects, ALICE);
    replaced(projects, alice(), policy(FOR_EVERYONE, "NONE"));
    expectProblem(client, itemPath(projects), heidi(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);

    List<ItemPolicy> answered = replaced(projects, alice());

    assertThat(answered).isEmpty();
    assertThat(policyRowsOn(projects)).isZero();
    assertThat(capabilitiesOn(projects, heidi()).getDelete()).isTrue();
  }

  @Test
  @DisplayName("a policy sent as it is keeps its setter and time, a changed level names the caller, one left out goes")
  void aReplacementChangesOnlyWhatDiffers() {
    fixtures.ownedBy(projects, ALICE);
    List<ItemPolicy> setByAlice = replaced(projects, alice(),
        policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "ASSIGN"), policy(forUser(DEFAULT_SUBJECT), "WRITE"));

    List<ItemPolicy> afterHeidi = replaced(projects, heidi(),
        policy(forUser(HEIDI), "ASSIGN"), policy(FOR_EVERYONE, "LIST"));

    assertThat(afterHeidi).hasSize(2);

    ItemPolicy forEveryone = afterHeidi.getFirst();
    assertThat(forEveryone.getLevel()).isEqualTo(AccessLevel.LIST);
    assertThat(forEveryone.getSetBy().getSubject()).isEqualTo(HEIDI);
    assertThat(forEveryone.getSetAt()).isAfter(setByAlice.getFirst().getSetAt());

    ItemPolicy forHeidi = afterHeidi.getLast();
    assertThat(forHeidi).isEqualTo(setByAlice.get(1));
  }

  @Test
  @DisplayName("a caller a folder's policy gives assign sets policies on it and beneath it; one it gives delete does not")
  void aCallerGivenAssignSetsPoliciesOnTheFolderAndBeneathIt() {
    fixtures.writePolicy(projects, EVERYONE, LEVEL_DELETE);
    fixtures.writePolicy(projects, attributesOf(HEIDI), LEVEL_ASSIGN);

    replaced(report, heidi(), policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "ASSIGN"));
    replaced(projects, heidi(), policy(FOR_EVERYONE, "WRITE"), policy(forUser(HEIDI), "ASSIGN"));

    expectProblem(replacementOf(drafts, acmeMember(), policy(FOR_EVERYONE, "DELETE")),
        HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(client, policiesPath(drafts), acmeMember(), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    assertThat(policyRowsOn(drafts)).isZero();
  }

  @ParameterizedTest
  @ValueSource(ints = {LEVEL_NONE, LEVEL_READ})
  @DisplayName("the owner of an item in a folder that gives them less sets a policy naming them and has its level")
  void anOwnerLiftsARestrictionFromAboveForTheirItem(int levelTheFolderGivesEveryone) {
    fixtures.writePolicy(projects, EVERYONE, levelTheFolderGivesEveryone);
    fixtures.ownedBy(report, ALICE);
    assertThat(capabilitiesOn(report, alice()).getWrite()).isFalse();

    replaced(report, alice(), policy(forUser(ALICE), "DELETE"));

    assertThat(capabilitiesOn(report, alice()).getDelete()).isTrue();
    expectProblem(client, itemPath(report), heidi(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("a replacement after which the caller could no longer set the item's policies is refused whole")
  void aReplacementThatTakesTheCallersOwnRightIsRefused() {
    fixtures.writePolicy(projects, EVERYONE, LEVEL_DELETE);
    fixtures.writePolicy(projects, attributesOf(HEIDI), LEVEL_ASSIGN);

    expectProblem(replacementOf(projects, heidi(), policy(FOR_EVERYONE, "READ")),
        HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(policyRowsOn(projects)).isEqualTo(2);
    assertThat(capabilitiesOn(projects, acmeMember()).getDelete()).isTrue();
  }

  @Test
  @DisplayName("an absent, foreign, trashed or hidden item, and the root, answer 404 alike to a read and a replacement")
  void anItemTheCallerMayNotSeeIsNotFound() {
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 0, 'Plans', 'seed', 'seed')
        """.formatted(fixtures.rootOf(GLOBEX)));
    fixtures.writePolicy(drafts, EVERYONE, LEVEL_NONE);
    fixtures.trash(report);

    List<String> unseenItems = List.of(
        "999999",
        "no-stored-id",
        String.valueOf(fixtures.idOf(GLOBEX, "Plans")),
        String.valueOf(report),
        String.valueOf(drafts),
        String.valueOf(fixtures.rootOf(ACME)));

    for (String unseenItem : unseenItems) {
      expectProblem(client, policiesPath(unseenItem), alice(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
      expectProblem(replacementAt(policiesPath(unseenItem), alice(), policies(policy(FOR_EVERYONE, "READ"))),
          HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }

    assertThat(fixtures.rowsOf("acl.access_policy")).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{}",
      "{\"policies\": null}",
      "{\"policies\": [{\"attributes\": {}}]}",
      "{\"policies\": [{\"level\": \"READ\"}]}",
      "{\"policies\": [{\"attributes\": {}, \"level\": \"OWNER\"}]}",
      "{\"policies\": [{\"attributes\": {}, \"level\": \"read\"}]}",
      "{\"policies\": [{\"attributes\": {\"subject\": \"\"}, \"level\": \"READ\"}]}",
      "{\"policies\": [{\"attributes\": {\"subject\": \"a\\u0000b\"}, \"level\": \"READ\"}]}",
      "{\"policies\": [{\"attributes\": {\"subject\": \"a\\ud800\"}, \"level\": \"READ\"}]}",
      "{\"policies\": [null]}",
      "{\"policies\": [{\"attributes\": {\"subject\": null}, \"level\": \"ASSIGN\"}]}",
      "{\"policies\": [{\"attributes\": {}, \"level\": \"READ\"}], \"inherit\": false}",
      "{\"policies\": [",
      ""
  })
  @DisplayName("a body off the schema is refused and changes nothing")
  void aBodyOffTheSchemaIsRefused(String body) {
    fixtures.ownedBy(projects, ALICE);

    expectProblem(replacementAt(policiesPath(projects), alice(), body), HttpStatus.BAD_REQUEST, INVALID_REQUEST);

    assertThat(policyRowsOn(projects)).isZero();
  }

  @Test
  @DisplayName("a subject of characters outside the Basic Multilingual Plane is kept as sent")
  void aSubjectOutsideTheBasicMultilingualPlaneIsKeptAsSent() {
    fixtures.ownedBy(projects, ALICE);
    String subjectWithAnEmoji = "sub-\ud83d\ude00";

    List<ItemPolicy> answered = replaced(projects, alice(), policy(forUser(subjectWithAnEmoji), "READ"));

    assertThat(answered).extracting(policy -> policy.getAttributes().getSubject()).containsExactly(subjectWithAnEmoji);
  }

  @Test
  @DisplayName("an item takes a hundred policies and no more")
  void anItemTakesAHundredPoliciesAndNoMore() {
    fixtures.ownedBy(projects, ALICE);

    expectProblem(replacementOf(projects, alice(), policiesForUsers(MOST_POLICIES_OF_AN_ITEM + 1)),
        HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    assertThat(policyRowsOn(projects)).isZero();

    assertThat(replaced(projects, alice(), policiesForUsers(MOST_POLICIES_OF_AN_ITEM)))
        .hasSize(MOST_POLICIES_OF_AN_ITEM);
  }

  @Test
  @DisplayName("an attribute policies cannot name is refused, and the answer points at it")
  void anAttributePoliciesCannotNameIsRefused() {
    fixtures.ownedBy(projects, ALICE);

    replacementOf(projects, alice(), policy("{\"department\": \"finance\"}", "READ"))
        .expectStatus().isBadRequest()
        .expectBody()
        .jsonPath("$.type").isEqualTo(INVALID_REQUEST)
        .jsonPath("$.errors[0].pointer").isEqualTo("/policies/0/attributes/department");

    assertThat(policyRowsOn(projects)).isZero();
  }

  @Test
  @DisplayName("a second policy for the same attributes is refused, and the answer points at it")
  void aSecondPolicyForTheSameAttributesIsRefused() {
    fixtures.ownedBy(projects, ALICE);

    replacementOf(projects, alice(),
        policy(forUser(HEIDI), "READ"), policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "WRITE"))
        .expectStatus().isBadRequest()
        .expectBody()
        .jsonPath("$.type").isEqualTo(INVALID_REQUEST)
        .jsonPath("$.errors[0].pointer").isEqualTo("/policies/2");

    assertThat(policyRowsOn(projects)).isZero();
  }

  @Test
  void aBodyThatIsNotJsonIsAnUnsupportedMediaType() {
    fixtures.ownedBy(projects, ALICE);

    client.mutateWith(alice()).put().uri(policiesPath(projects))
        .contentType(MediaType.TEXT_PLAIN)
        .bodyValue("everyone may read")
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
  }

  @Test
  @DisplayName("a replacement answers the tag a read of the policies answers, which is not the one before")
  void aReplacementAnswersTheTagOfThePoliciesItLeft() {
    fixtures.ownedBy(projects, ALICE);
    String tagBefore = policiesTagOf(projects);

    String answeredTag = replacementOf(projects, alice(), policy(FOR_EVERYONE, "READ"))
        .expectStatus().isOk()
        .returnResult(Void.class)
        .getResponseHeaders().getETag();

    assertThat(answeredTag).isNotNull().isNotEqualTo(tagBefore).isEqualTo(policiesTagOf(projects));
  }

  @Test
  @DisplayName("If-Match naming the policies' current tag, among others or as an asterisk, replaces them")
  void ifMatchNamingTheCurrentTagReplacesThePolicies() {
    fixtures.ownedBy(projects, ALICE);

    conditionalReplacementOf(projects, policiesTagOf(projects), policy(FOR_EVERYONE, "READ")).expectStatus().isOk();

    String amongOthers = A_TAG_OF_NO_ITEM + ", " + policiesTagOf(projects);

    conditionalReplacementOf(projects, amongOthers, policy(FOR_EVERYONE, "WRITE")).expectStatus().isOk();
    conditionalReplacementOf(projects, "*", policy(FOR_EVERYONE, "LIST")).expectStatus().isOk();

    assertThat(levelFor(null, policiesOf(projects, alice()))).isEqualTo(AccessLevel.LIST);
  }

  @Test
  @DisplayName("If-Match naming policies replaced since changes nothing: a policy another setter removed stays removed")
  void ifMatchNamingPoliciesReplacedSinceChangesNothing() {
    fixtures.ownedBy(projects, ALICE);
    replaced(projects, alice(), policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "WRITE"));
    String tagTheCallerRead = policiesTagOf(projects);
    replaced(projects, alice(), policy(FOR_EVERYONE, "READ"));

    conditionalReplacementOf(projects, tagTheCallerRead, policy(FOR_EVERYONE, "LIST"), policy(forUser(HEIDI), "WRITE"))
        .expectStatus().isEqualTo(HttpStatus.PRECONDITION_FAILED)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(PRECONDITION_FAILED);

    List<ItemPolicy> left = policiesOf(projects, alice());

    assertThat(left).hasSize(1);
    assertThat(levelFor(null, left)).isEqualTo(AccessLevel.READ);
  }

  @ParameterizedTest
  @ValueSource(strings = {"W/%s", "not-a-tag", "\"\""})
  @DisplayName("If-Match compares strongly: the current tag as a weak one, and a value that is no tag, match nothing")
  void ifMatchThatNamesNoStrongCurrentTagChangesNothing(String ifMatchPattern) {
    fixtures.ownedBy(projects, ALICE);
    String ifMatch = ifMatchPattern.formatted(policiesTagOf(projects));

    expectProblem(conditionalReplacementOf(projects, ifMatch, policy(FOR_EVERYONE, "READ")),
        HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);

    assertThat(policyRowsOn(projects)).isZero();
  }

  @Test
  @DisplayName("a caller who may not set policies is told so whatever If-Match says: the precondition is not looked at")
  void aRefusalComesBeforeThePrecondition() {
    WebTestClient.ResponseSpec refusedReplacement = requestAt(
            policiesPath(projects), heidi(), policies(policy(FOR_EVERYONE, "READ")))
        .header(HttpHeaders.IF_MATCH, A_TAG_OF_NO_ITEM)
        .exchange();

    expectProblem(refusedReplacement, HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  @DisplayName("policies changed while a conditional replacement waits for the item's row fail its precondition")
  void policiesChangedWhileAConditionalReplacementWaitsFailItsPrecondition() {
    fixtures.ownedBy(projects, ALICE);
    String setByAnother = """
        insert into acl.access_policy (company_id, node_id, attributes, level)
        select company_id, node_id, '%s', %d from node where node_id = %d
        """.formatted(attributesOf(HEIDI), LEVEL_WRITE, projects);
    WebTestClient.RequestHeadersSpec<?> conditionalReplacement = requestAt(
            policiesPath(projects), alice(), policies(policy(FOR_EVERYONE, "READ")))
        .header(HttpHeaders.IF_MATCH, policiesTagOf(projects));

    Mono<HttpStatus> replacementStatus = fixtures.answeredOnceTheOtherCommitted(
        setByAnother, () -> statusOf(conditionalReplacement.exchange()));

    expectAnswer(replacementStatus, HttpStatus.PRECONDITION_FAILED);
    assertThat(policiesOf(projects, alice())).extracting(policy -> policy.getAttributes().getSubject())
        .containsExactly(HEIDI);
  }

  @Test
  @DisplayName("a setter whose right is withdrawn while their replacement waits for the item's row changes nothing")
  void aRightWithdrawnWhileTheReplacementWaitsChangesNothing() {
    fixtures.writePolicy(projects, EVERYONE, LEVEL_DELETE);
    fixtures.writePolicy(projects, attributesOf(HEIDI), LEVEL_ASSIGN);
    Mono<Void> rightWithdrawn = fixtures.sql("""
            update acl.access_policy set level = %d where node_id = %d and attributes = '%s'
            """.formatted(LEVEL_DELETE, projects, attributesOf(HEIDI)))
        .then();

    Mono<HttpStatus> replacementStatus = fixtures.answeredOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(report),
        rightWithdrawn,
        () -> statusOf(replacementOf(report, heidi(), policy(FOR_EVERYONE, "READ"), policy(forUser(HEIDI), "ASSIGN"))));

    expectAnswer(replacementStatus, HttpStatus.FORBIDDEN);
    assertThat(policyRowsOn(report)).isZero();
  }

  @Test
  @DisplayName("a caller who may not set an item's policies is refused without waiting for the item's row")
  void aCallerWithoutTheRightIsRefusedWithoutWaitingForTheRow() {
    WebTestClient.RequestHeadersSpec<?> replacement =
        requestAt(policiesPath(report), acmeMember(), policies(policy(FOR_EVERYONE, "READ")));

    Mono<HttpStatus> statusWhileAnotherHoldsTheRow = Mono.usingWhen(
        fixtures.openConnection(),
        other -> Mono.from(other.beginTransaction())
            .then(FixtureDatabase.execute(other, rowHeldAsAnUpdateHoldsIt(report)))
            .then(statusOnceAnswered(replacement)),
        FixtureDatabase::close);

    expectAnswer(statusWhileAnotherHoldsTheRow, HttpStatus.FORBIDDEN);
  }

  @Test
  @DisplayName("an item trashed while the replacement of its policies waits for its row is no longer found")
  void anItemTrashedWhileTheReplacementWaitsIsNoLongerFound() {
    fixtures.ownedBy(projects, ALICE);

    Mono<HttpStatus> replacementStatus = fixtures.answeredOnceTheOtherCommitted(
        FixtureDatabase.trashing(report),
        () -> statusOf(replacementOf(report, alice(), policy(FOR_EVERYONE, "READ"))));

    expectAnswer(replacementStatus, HttpStatus.NOT_FOUND);
    assertThat(policyRowsOn(report)).isZero();
  }

  @Test
  @DisplayName("a stand-in sets the policies of an item only while its owner is inactive, and they stay afterwards")
  void aStandInSetsThePoliciesOfAnItemOnlyWhileItsOwnerIsInactive() {
    fixtures.ownedBy(report, HEIDI);
    JwtMutator standIn = standingIn(alice());
    String readForEveryone = policy(FOR_EVERYONE, "READ");

    expectProblem(replacementOf(report, standIn, readForEveryone), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    userStatusSet(HEIDI, "INACTIVE");

    expectProblem(replacementOf(report, alice(), readForEveryone), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    assertThat(capabilitiesOn(report, standIn).getAssign()).isTrue();
    assertThat(replaced(report, standIn, readForEveryone)).hasSize(1);

    userStatusSet(HEIDI, "ACTIVE");

    expectProblem(replacementOf(report, standIn), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    assertThat(policyRowsOn(report)).isOne();
  }

  @RepeatedTest(5)
  @DisplayName("two replacements of one item at once both succeed, and the item holds exactly what the later one sent")
  void twoReplacementsAtOnceLeaveWhatOneOfThemSent() {
    fixtures.ownedBy(projects, ALICE);
    fixtures.ownedBy(report, HEIDI);
    String alicesPolicies = policies(policy(FOR_EVERYONE, "READ"), policy(forUser(ALICE), "DELETE"));
    String heidisPolicies = policies(policy(FOR_EVERYONE, "LIST"), policy(forUser(HEIDI), "DELETE"));

    Mono<HttpStatus> alicesStatus = statusOnceAnswered(requestAt(policiesPath(report), alice(), alicesPolicies));
    Mono<HttpStatus> heidisStatus = statusOnceAnswered(requestAt(policiesPath(report), heidi(), heidisPolicies));

    expectAnswerThat(Mono.zip(alicesStatus, heidisStatus), statuses -> {
      assertThat(statuses.getT1()).isEqualTo(HttpStatus.OK);
      assertThat(statuses.getT2()).isEqualTo(HttpStatus.OK);
    });

    List<ItemPolicy> left = policiesOf(report, alice());
    AccessLevel levelForEveryone = levelFor(null, left);
    String namedUser = ALICE;

    if (levelForEveryone == AccessLevel.LIST) {
      namedUser = HEIDI;
    }

    assertThat(left).extracting(policy -> policy.getAttributes().getSubject())
        .containsExactlyInAnyOrder(null, namedUser);
    assertThat(levelFor(namedUser, left)).isEqualTo(AccessLevel.DELETE);
  }

  private static Mono<HttpStatus> statusOnceAnswered(WebTestClient.RequestHeadersSpec<?> request) {
    return Mono.fromCallable(() -> statusOf(request.exchange()))
        .subscribeOn(Schedulers.boundedElastic());
  }

  private static AccessLevel levelFor(String subject, List<ItemPolicy> policies) {
    for (ItemPolicy policy : policies) {
      if (Objects.equals(policy.getAttributes().getSubject(), subject)) {
        return policy.getLevel();
      }
    }

    throw new AssertionError("no policy for " + subject);
  }

  private void userStatusSet(String subject, String status) {
    client.mutateWith(acmeAdministrator()).post().uri(USER_STATUS_CHANGES)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(userStatusChange(subject, status))
        .exchange()
        .expectStatus().isOk();
  }

  private long policyRowsOn(long itemId) {
    return fixtures.rowsOf("acl.access_policy where node_id = " + itemId);
  }

  private Capabilities capabilitiesOn(long itemId, JwtMutator caller) {
    return bodyAt(client, itemPath(itemId), caller, Item.class).getCapabilities();
  }

  private List<ItemPolicy> policiesOf(long itemId, JwtMutator caller) {
    return bodyAt(client, policiesPath(itemId), caller, ItemPolicies.class).getPolicies();
  }

  private String policiesTagOf(long itemId) {
    return tagAt(client, policiesPath(itemId), alice());
  }

  private WebTestClient.ResponseSpec conditionalReplacementOf(long itemId, String ifMatch, String... policies) {
    return requestAt(policiesPath(itemId), alice(), policies(policies))
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .exchange();
  }

  private List<ItemPolicy> replaced(long itemId, JwtMutator caller, String... policies) {
    ItemPolicies answered = replacementOf(itemId, caller, policies)
        .expectStatus().isOk()
        .expectBody(ItemPolicies.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(answered).getPolicies();
  }

  private WebTestClient.ResponseSpec replacementOf(long itemId, JwtMutator caller, String... policies) {
    return replacementAt(policiesPath(itemId), caller, policies(policies));
  }

  private WebTestClient.ResponseSpec replacementAt(String path, JwtMutator caller, String body) {
    return requestAt(path, caller, body).exchange();
  }

  private WebTestClient.RequestHeadersSpec<?> requestAt(String path, JwtMutator caller, String body) {
    return client.mutateWith(caller).put().uri(path)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body);
  }

  private static String[] policiesForUsers(int count) {
    List<String> policies = new ArrayList<>();

    for (int user = 0; user < count; user++) {
      policies.add(policy(forUser("sub-user-" + user), "READ"));
    }

    return policies.toArray(String[]::new);
  }

  private static String policies(String... policies) {
    return "{\"policies\": [" + String.join(", ", policies) + "]}";
  }

  private static String policy(String attributes, String level) {
    return "{\"attributes\": %s, \"level\": \"%s\"}".formatted(attributes, level);
  }

  private static String forUser(String subject) {
    return "{\"subject\": \"%s\"}".formatted(subject);
  }
}

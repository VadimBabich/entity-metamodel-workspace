package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.FOLDER_TOO_DEEP;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_NAME;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.NAME_TAKEN;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Creating a folder")
class FolderCreationIT {

  private static final int CREATES_AT_ONCE = 8;
  private static final String LONGEST_NAME = "n".repeat(255);
  private static final String OF_THE_LIVE_ITEMS_NAMED = " from node where name = :name and deleted_at is null";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  FolderProperties folders;

  private long projects;

  @BeforeEach
  void seedAFolderWithAFileAndATrashedFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Archive'), (0, 'Binned')");
    fixtures.run("update node set deleted_at = now() where name = 'Binned'");
  }

  @Test
  @DisplayName("a folder created in a folder belongs to its creator and is listed there")
  void aFolderCreatedInAFolderBelongsToItsCreatorAndIsListedThere() {
    Item created = createdIn(childrenPath(projects), "Drafts");

    assertThat(created.getKind()).isEqualTo(NodeKind.FOLDER);
    assertThat(created.getName()).isEqualTo("Drafts");
    assertThat(created.getParentId()).isEqualTo(wireIdOf(projects));
    assertThat(created.getCreatedBy().getSubject()).isEqualTo(ALICE);
    assertThat(created.getModifiedBy().getSubject()).isEqualTo(ALICE);
    assertThat(created.getModifiedAt()).isEqualTo(created.getCreatedAt());
    assertThat(created.getCapabilities().getWrite()).isTrue();
    assertThat(ownerOf("Drafts")).isEqualTo(ALICE);
    assertThat(namesWalking(client, childrenPath(projects), alice())).contains("Drafts");
  }

  @Test
  @DisplayName("the answer names where the folder is read and carries the tag that read answers")
  void theAnswerNamesWhereTheFolderIsReadAndCarriesItsTag() {
    EntityExchangeResult<Item> creation = creationOf(childrenPath(projects), "Drafts")
        .expectStatus().isCreated()
        .expectHeader().contentType(MediaType.APPLICATION_JSON)
        .expectBody(Item.class)
        .returnResult();
    String location = creation.getResponseHeaders().getFirst(HttpHeaders.LOCATION);
    String createdTag = creation.getResponseHeaders().getETag();

    assertThat(location).isEqualTo(itemPath(fixtures.idOf(ACME, "Drafts")));
    assertThat(createdTag).isNotNull();

    client.mutateWith(alice()).get().uri(Objects.requireNonNull(location)).exchange()
        .expectStatus().isOk()
        .expectHeader().valueEquals(HttpHeaders.ETAG, createdTag);
  }

  @Test
  @DisplayName("a top-level folder is created under the company's root, names no parent and is listed at the top")
  void aTopLevelFolderIsCreatedUnderTheRoot() {
    Item created = createdIn(TOP_LEVEL, "Finance");

    assertThat(created.getParentId()).isNull();
    assertThat(parentOf("Finance")).isEqualTo(fixtures.rootOf(ACME));
    assertThat(ownerOf("Finance")).isEqualTo(ALICE);
    assertThat(namesWalking(client, TOP_LEVEL, alice())).containsExactly("Finance", "Projects");
  }

  @Test
  @DisplayName("a folder the caller may see but not write to refuses the creation and gains nothing")
  void aFolderTheCallerMayNotWriteToRefusesTheCreation() {
    fixtures.writePolicy(projects, EVERYONE, LEVEL_READ);

    expectProblem(creationOf(childrenPath(projects), "Drafts"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(liveItemsNamed("Drafts")).isZero();
  }

  @Test
  @DisplayName("a caller the root's policy keeps below write creates no top-level folder")
  void aCallerBelowWriteOnTheRootCreatesNoTopLevelFolder() {
    fixtures.run("delete from acl.access_policy");
    fixtures.writePolicy(fixtures.rootOf(ACME), EVERYONE, LEVEL_READ);

    expectProblem(creationOf(TOP_LEVEL, "Finance"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(liveItemsNamed("Finance")).isZero();
  }

  @Test
  @DisplayName("a hidden folder, a file, a trashed folder, another company's folder and an absent id answer alike")
  void whatIsNotAFolderTheCallerSeesAnswersLikeAnAbsentId() {
    long hidden = fixtures.idOf(ACME, "Archive");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select company_id, node_id, 0, 'Plans', 'seed', 'seed' from node where company_id = 2 and parent_id is null
        """);
    List<Long> notAFolderAliceSees = List.of(
        hidden,
        fixtures.idOf(ACME, "report.pdf"),
        fixtures.idOf(ACME, "Binned"),
        fixtures.idOf("globex", "Plans"),
        fixtures.rootOf(ACME),
        999_999L);

    for (long folderId : notAFolderAliceSees) {
      expectProblem(creationOf(childrenPath(folderId), "Drafts"), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    }

    assertThat(liveItemsNamed("Drafts")).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"Archive", "report.pdf"})
  @DisplayName("a live sibling of the same name, folder or file, refuses the creation and is named")
  void aLiveSiblingOfTheSameNameRefusesTheCreationAndIsNamed(String takenName) {
    creationOf(childrenPath(projects), takenName)
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.title").isEqualTo("Name taken")
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(fixtures.idOf(ACME, takenName)));

    assertThat(liveItemsNamed(takenName)).isOne();
  }

  @Test
  void aLiveTopLevelFolderOfTheSameNameRefusesTheCreation() {
    creationOf(TOP_LEVEL, "Projects")
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(projects));
  }

  @Test
  @DisplayName("a sibling the caller may not see still holds its name, and the refusal does not name it")
  void aHiddenSiblingHoldsItsNameUnnamed() {
    fixtures.writePolicy(fixtures.idOf(ACME, "Archive"), EVERYONE, LEVEL_NONE);

    creationOf(childrenPath(projects), "Archive")
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").doesNotExist();
  }

  @Test
  void aTrashedSiblingDoesNotHoldItsName() {
    Item created = createdIn(childrenPath(projects), "Binned");

    assertThat(created.getName()).isEqualTo("Binned");
  }

  @ParameterizedTest
  @ValueSource(strings = {"archive", "ARCHIVE", "aRCHIVE"})
  @DisplayName("a name that differs from a live sibling's by case only is taken, and the sibling is named")
  void aNameIsHeldWithoutRegardToCase(String nameInAnotherCase) {
    creationOf(childrenPath(projects), nameInAnotherCase)
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(fixtures.idOf(ACME, "Archive")));
  }

  @Test
  @DisplayName("a full-width letter is another letter: folding joins cases and Unicode forms, not look-alikes")
  void aFullWidthLetterIsAnotherLetter() {
    Item created = createdIn(childrenPath(projects), "\uff21rchive");

    assertThat(created.getName()).isEqualTo("\uff21rchive");
  }

  @Test
  @DisplayName("a composed and a decomposed accent spell one name, stored as each caller sent it")
  void aComposedAndADecomposedAccentSpellOneName() {
    Item composed = createdIn(childrenPath(projects), "caf\u00e9");

    creationOf(childrenPath(projects), "cafe\u0301")
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.existingItemId").isEqualTo(composed.getId());

    assertThat(composed.getName()).isEqualTo("caf\u00e9");
  }

  @Test
  void aNameIsHeldInItsOwnFolderOnly() {
    createdIn(childrenPath(fixtures.idOf(ACME, "Archive")), "Archive");

    assertThat(liveItemsNamed("Archive")).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"a/b", "/", ".", "..", " leading", "trailing ", "\ttab", "line\nbreak", "nul\u0000",
      "next\u0085line", " no-break", "ideographic　"})
  void aNameThatBreaksARuleBeyondTheSchemaIsAnInvalidName(String refusedName) {
    creationOf(childrenPath(projects), refusedName)
        .expectStatus().isBadRequest()
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(INVALID_NAME)
        .jsonPath("$.title").isEqualTo("Invalid name");
  }

  @ParameterizedTest
  @ValueSource(strings = {"...", ".hidden", "two words", "back\\slash", "naïve 文件 📁", "a.b."})
  void aNameWithinTheRulesIsStoredAsSent(String acceptedName) {
    Item created = createdIn(childrenPath(projects), acceptedName);

    assertThat(created.getName()).isEqualTo(acceptedName);
  }

  @Test
  void aNameOfTheLongestLengthIsAcceptedAndOneLongerIsNot() {
    createdIn(childrenPath(projects), LONGEST_NAME);

    expectProblem(creationOf(childrenPath(projects), LONGEST_NAME + "n"), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"name\": \"\"}", "{\"name\": null}", "{\"name\": ", "[]", ""})
  void aBodyOutsideItsSchemaIsAnInvalidRequest(String body) {
    WebTestClient.ResponseSpec refusal = client.mutateWith(alice()).post().uri(childrenPath(projects))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange();

    expectProblem(refusal, HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  @DisplayName("a member the body's schema does not name is refused and pointed at, and nothing is created")
  void aMemberTheSchemaDoesNotNameIsRefusedAndPointedAt() {
    client.mutateWith(alice()).post().uri(childrenPath(projects))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\": \"Drafts\", \"owner/of~it\": \"sub-heidi\"}")
        .exchange()
        .expectStatus().isBadRequest()
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(INVALID_REQUEST)
        .jsonPath("$.errors.length()").isEqualTo(1)
        .jsonPath("$.errors[0].pointer").isEqualTo("/owner~1of~0it")
        .jsonPath("$.errors[0].detail").isNotEmpty()
        .jsonPath("$.pointer").doesNotExist();

    assertThat(liveItemsNamed("Drafts")).isZero();
  }

  @Test
  void aBodyThatIsNotJsonIsAnUnsupportedMediaType() {
    client.mutateWith(alice()).post().uri(childrenPath(projects))
        .contentType(MediaType.TEXT_PLAIN)
        .bodyValue("Drafts")
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
  }

  @Test
  @DisplayName("of several creations of one name at once, one creates the folder and the others are refused")
  void ofSeveralCreationsOfOneNameAtOnceOneSucceeds() {
    Mono<HttpStatus> creation = Mono.fromCallable(() -> statusOfCreating("Drafts"))
        .subscribeOn(Schedulers.boundedElastic());
    Mono<List<HttpStatus>> statuses = Flux.range(0, CREATES_AT_ONCE)
        .flatMap(_ -> creation, CREATES_AT_ONCE)
        .collectList();

    StepVerifier.create(statuses)
        .assertNext(answered -> {
          assertThat(answered).filteredOn(HttpStatus.CREATED::equals).hasSize(1);
          assertThat(answered).filteredOn(HttpStatus.CONFLICT::equals).hasSize(CREATES_AT_ONCE - 1);
        })
        .verifyComplete();

    assertThat(liveItemsNamed("Drafts")).isOne();
  }

  @Test
  @DisplayName("a folder at the greatest depth takes no folder, and says so; the one above it still does")
  void aFolderAtTheGreatestDepthTakesNoFolder() {
    int greatestDepth = folders.greatestDepth();
    fixtures.run("""
        do $$
        declare
          parent bigint := %d;
        begin
          for depth in 2..%d loop
            insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
            values (1, parent, 0, 'depth-' || depth, 'seed', 'seed')
            returning node_id into parent;
          end loop;
        end
        $$
        """.formatted(projects, greatestDepth));
    long deepestFolder = fixtures.idOf(ACME, "depth-" + greatestDepth);
    long folderAboveIt = fixtures.idOf(ACME, "depth-" + (greatestDepth - 1));

    creationOf(childrenPath(deepestFolder), "one-deeper")
        .expectStatus().isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.type").isEqualTo(FOLDER_TOO_DEEP)
        .jsonPath("$.title").isEqualTo("Folder too deep");

    assertThat(liveItemsNamed("one-deeper")).isZero();
    assertThat(createdIn(childrenPath(folderAboveIt), "beside-the-deepest").getCapabilities().getWrite()).isTrue();
  }

  @Test
  @DisplayName("a caller who may not write to the deepest folder is told that, not how deep it is")
  void aRefusalForTheLevelComesBeforeTheDepth() {
    fixtures.insertChildren(projects, "kind_rank, name", "(0, 'Closed')");
    long closed = fixtures.idOf(ACME, "Closed");
    fixtures.writePolicy(closed, EVERYONE, LEVEL_READ);

    expectProblem(creationOf(childrenPath(closed), "Drafts"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  void aNameHoldingAnUnassignedCodePointIsAnInvalidName() {
    expectProblem(creationOf(childrenPath(projects), "unassigned\u0378"), HttpStatus.BAD_REQUEST, INVALID_NAME);
  }

  @Test
  @DisplayName("a policy lowered while the creation waits for another's uncommitted folder of that name creates nothing")
  void aPolicyLoweredWhileTheCreationWaitsCreatesNothing() {
    String sameNameByAnother = """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'Drafts', 'seed', 'seed')
        """.formatted(projects);
    Mono<HttpStatus> creationStatus = fixtures.answeredOnceTheOtherRolledBack(
        sameNameByAnother,
        fixtures.policyWritten(projects, EVERYONE, LEVEL_READ),
        () -> statusOfCreating("Drafts"));

    expectAnswer(creationStatus, HttpStatus.FORBIDDEN);

    assertThat(liveItemsNamed("Drafts")).isZero();
  }

  @Test
  @DisplayName("a creation in a folder another transaction is trashing waits for it, and creates nothing in the trash")
  void aCreationInAFolderBeingTrashedCreatesNothing() {
    String trashedByAnother = trashing(projects);
    Mono<HttpStatus> creationStatus = fixtures.answeredOnceTheOtherCommitted(
        trashedByAnother, () -> statusOfCreating("Drafts"));

    expectAnswer(creationStatus, HttpStatus.NOT_FOUND);

    assertThat(liveItemsNamed("Drafts")).isZero();
  }

  @Test
  @DisplayName("a member of another company creates in their own company, never in this one")
  void aCallerOfAnotherCompanyCreatesNothingHere() {
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy("globex");

    WebTestClient.ResponseSpec refusal = client.mutateWith(memberOf("globex", "sub-bob")).post()
        .uri(childrenPath(projects))
        .bodyValue(Map.of("name", "Drafts"))
        .exchange();

    expectProblem(refusal, HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  private Item createdIn(String collectionPath, String name) {
    Item created = creationOf(collectionPath, name)
        .expectStatus().isCreated()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(created);
  }

  private WebTestClient.ResponseSpec creationOf(String collectionPath, String name) {
    return client.mutateWith(alice()).post().uri(collectionPath)
        .bodyValue(Map.of("name", name))
        .exchange();
  }

  private HttpStatus statusOfCreating(String name) {
    return statusOf(creationOf(childrenPath(projects), name));
  }

  private String ownerOf(String itemName) {
    String owner = fixtures.sql("select owner" + OF_THE_LIVE_ITEMS_NAMED)
        .bind("name", itemName)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one()
        .block();

    return Objects.requireNonNull(owner);
  }

  private long parentOf(String itemName) {
    return fixtures.longSelectedBy("select parent_id" + OF_THE_LIVE_ITEMS_NAMED, Map.of("name", itemName));
  }

  private long liveItemsNamed(String itemName) {
    return fixtures.longSelectedBy("select count(*)" + OF_THE_LIVE_ITEMS_NAMED, Map.of("name", itemName));
  }
}

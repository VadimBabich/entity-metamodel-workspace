package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_DELETE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.rowHeldAsAnUpdateHoldsIt;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.trashing;
import static io.github.vadimbabich.workspace.support.ListingRequests.A_TAG_OF_NO_ITEM;
import static io.github.vadimbabich.workspace.support.ListingRequests.MERGE_PATCH;
import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.currentTagOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.descendantsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.restorationPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.FILE_AT_TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ProblemTypes.FOLDER_INTO_ITSELF;
import static io.github.vadimbabich.workspace.support.ProblemTypes.FOLDER_TOO_DEEP;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_NAME;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.NAME_TAKEN;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PRECONDITION_FAILED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@WorkspaceIntegrationTest
@DisplayName("Moving an item")
class ItemMoveIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  FolderProperties folders;

  private long root;
  private long projects;
  private long report;
  private long drafts;
  private long notes;
  private long archive;
  private long old;

  // Projects holds report.pdf and Drafts, which holds Notes, which holds note.txt; Archive holds Old.
  @BeforeEach
  void seedTwoTopLevelFoldersOneHoldingAFileAndANestedFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    root = fixtures.rootOf(ACME);
    fixtures.insertChildren(root, "kind_rank, name", "(0, 'Archive')");
    archive = fixtures.idOf(ACME, "Archive");

    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Drafts')");
    report = fixtures.idOf(ACME, "report.pdf");
    drafts = fixtures.idOf(ACME, "Drafts");

    fixtures.insertChildren(drafts, "kind_rank, name", "(0, 'Notes')");
    notes = fixtures.idOf(ACME, "Notes");
    fixtures.insertChildren(notes, "kind_rank, name", "(1, 'note.txt')");

    fixtures.insertChildren(archive, "kind_rank, name", "(0, 'Old')");
    old = fixtures.idOf(ACME, "Old");
  }

  @Test
  @DisplayName("a moved file keeps its id, name and creator, and its last modification is the move, by the caller")
  void aMovedFileWasLastModifiedByTheCaller() {
    Item moved = movedTo(report, archive);

    assertThat(moved.getId()).isEqualTo(wireIdOf(report));
    assertThat(moved.getName()).isEqualTo("report.pdf");
    assertThat(moved.getParentId()).isEqualTo(wireIdOf(archive));
    assertThat(moved.getCreatedBy().getSubject()).isEqualTo("seed");
    assertThat(moved.getModifiedBy().getSubject()).isEqualTo(ALICE);
    assertThat(moved.getModifiedAt()).isAfter(moved.getCreatedAt());
    assertThat(namesWalking(client, childrenPath(projects), alice())).containsExactly("Drafts");
    assertThat(namesWalking(client, childrenPath(archive), alice())).containsExactly("Old", "report.pdf");
  }

  @Test
  void aMovedFolderTakesEverythingInItAlong() {
    movedTo(drafts, archive);

    assertThat(namesWalking(client, descendantsPath(projects), alice())).containsExactly("report.pdf");
    assertThat(namesWalking(client, descendantsPath(archive), alice()))
        .containsExactlyInAnyOrder("Drafts", "Notes", "note.txt", "Old");
  }

  @Test
  @DisplayName("one patch moves and renames, and the answer carries the tag a read of the item then answers")
  void onePatchMovesAndRenames() {
    String patch = "{\"name\": \"final.pdf\", \"parentId\": \"%s\"}".formatted(wireIdOf(archive));

    String answeredTag = changeOf(report, patch)
        .expectStatus().isOk()
        .expectBody()
        .jsonPath("$.name").isEqualTo("final.pdf")
        .returnResult().getResponseHeaders().getETag();

    assertThat(parentOf(report)).isEqualTo(archive);
    assertThat(answeredTag).isNotNull().isEqualTo(currentTagOf(client, report, alice()));
  }

  @Test
  @DisplayName("null as the parent moves a folder to the top level, and a top-level folder moves into another")
  void aFolderMovesToTheTopLevelAndFromIt() {
    Item atTheTop = moveToTheTopLevel(drafts)
        .expectStatus().isOk()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    assertThat(atTheTop).isNotNull();
    assertThat(atTheTop.getParentId()).isNull();
    assertThat(namesWalking(client, TOP_LEVEL, alice())).containsExactly("Archive", "Drafts", "Projects");

    movedTo(archive, drafts);

    assertThat(namesWalking(client, TOP_LEVEL, alice())).containsExactly("Drafts", "Projects");
  }

  @Test
  @DisplayName("a live item of that name in the new folder refuses the move and is named; a trashed one does not")
  void anItemOfThatNameInTheNewFolderRefusesTheMoveAndIsNamed() {
    fixtures.insertChildren(archive, "kind_rank, name", "(1, 'REPORT.pdf')");
    long holder = fixtures.idOf(ACME, "REPORT.pdf");

    moveOf(report, archive)
        .expectStatus().isEqualTo(HttpStatus.CONFLICT)
        .expectBody()
        .jsonPath("$.type").isEqualTo(NAME_TAKEN)
        .jsonPath("$.existingItemId").isEqualTo(wireIdOf(holder));

    assertThat(parentOf(report)).isEqualTo(projects);

    fixtures.trash(holder);
    movedTo(report, archive);

    assertThat(parentOf(report)).isEqualTo(archive);
  }

  @Test
  @DisplayName("a name given with the move is held to the rules of a rename, and nothing is moved when it breaks one")
  void aNameGivenWithTheMoveIsHeldToTheRulesOfARename() {
    for (String brokenName : List.of("a/b", "unassigned\u0378.pdf")) {
      String patch = "{\"name\": \"%s\", \"parentId\": \"%s\"}".formatted(brokenName, wireIdOf(archive));

      expectProblem(changeOf(report, patch), HttpStatus.BAD_REQUEST, INVALID_NAME);
    }

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a folder moves neither into itself nor into a folder below it, at any depth")
  void aFolderDoesNotMoveIntoItself() {
    for (long destination : List.of(projects, drafts, notes)) {
      expectProblem(moveOf(projects, destination), HttpStatus.CONFLICT, FOLDER_INTO_ITSELF);
    }

    assertThat(parentOf(projects)).isEqualTo(root);
  }

  @Test
  void aFileDoesNotMoveToTheTopLevel() {
    expectProblem(moveToTheTopLevel(report), HttpStatus.UNPROCESSABLE_CONTENT, FILE_AT_TOP_LEVEL);

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a folder moves only as deep as the folders inside it, trashed ones too, still fit; a file always fits")
  void aFolderMovesOnlyAsDeepAsTheFoldersInsideItStillFit() {
    int greatestDepth = folders.greatestDepth();
    seedAChainOfFoldersBelow(old, greatestDepth);
    long roomForTwoLevels = fixtures.idOf(ACME, "depth-" + (greatestDepth - 2));
    long roomForOneLevel = fixtures.idOf(ACME, "depth-" + (greatestDepth - 1));
    long deepest = fixtures.idOf(ACME, "depth-" + greatestDepth);

    expectProblem(moveOf(drafts, roomForOneLevel), HttpStatus.UNPROCESSABLE_CONTENT, FOLDER_TOO_DEEP);

    fixtures.trash(notes);

    expectProblem(moveOf(drafts, roomForOneLevel), HttpStatus.UNPROCESSABLE_CONTENT, FOLDER_TOO_DEEP);
    assertThat(parentOf(drafts)).isEqualTo(projects);

    moveOf(drafts, roomForTwoLevels).expectStatus().isOk();
    moveOf(report, deepest).expectStatus().isOk();
  }

  @Test
  @DisplayName("without the level or the role delete an item is not moved, and the new folder is not looked for")
  void aMoveNeedsDeleteOnTheItem() {
    WebTestClient.ResponseSpec withTheRoleWrite = client
        .mutateWith(holdingOnly(alice(), "list", "read", "write"))
        .patch().uri(itemPath(report))
        .contentType(MERGE_PATCH)
        .bodyValue(intoFolder(archive))
        .exchange();

    expectProblem(withTheRoleWrite, HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    fixtures.writePolicy(report, EVERYONE, LEVEL_WRITE);

    expectProblem(moveOf(report, archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(moveOf(report, 999_999L), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("one item inside, at any depth, the caller may not delete or see refuses the move of the folder")
  void oneItemInsideTheCallerMayNotDeleteRefusesTheMove() {
    fixtures.writePolicy(notes, EVERYONE, LEVEL_NONE);

    expectProblem(moveOf(drafts, archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(parentOf(drafts)).isEqualTo(projects);
  }

  @Test
  @DisplayName("an item hidden from the caller refuses the move from the trash too, so its restore stays out of reach")
  void aHiddenItemInTheTrashRefusesTheMoveIntoTheCallersOwnFolder() {
    fixtures.run("update node set owner = '%s' where node_id = %d".formatted(ALICE, archive));
    fixtures.writePolicy(notes, EVERYONE, LEVEL_NONE);
    fixtures.trash(notes);

    expectProblem(moveOf(drafts, archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(parentOf(drafts)).isEqualTo(projects);
    client.mutateWith(alice()).post().uri(restorationPath(notes)).exchange().expectStatus().isNotFound();
  }

  @Test
  @DisplayName("an item hidden below a trashed folder refuses the move; trash the caller may delete does not")
  void anItemHiddenBelowATrashedFolderRefusesTheMove() {
    long note = fixtures.idOf(ACME, "note.txt");
    fixtures.trash(notes);
    fixtures.writePolicy(note, EVERYONE, LEVEL_NONE);

    expectProblem(moveOf(drafts, archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    fixtures.run("delete from acl.access_policy where node_id = " + note);
    movedTo(drafts, archive);

    assertThat(parentOf(drafts)).isEqualTo(archive);
  }

  @Test
  void aMoveNeedsWriteOnTheNewFolder() {
    fixtures.writePolicy(archive, EVERYONE, LEVEL_READ);

    expectProblem(moveOf(report, archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  void aMoveToTheTopLevelNeedsWriteThere() {
    fixtures.writePolicy(projects, EVERYONE, LEVEL_DELETE);
    fixtures.run("update acl.access_policy set level = %d where node_id = %d".formatted(LEVEL_READ, root));

    expectProblem(moveToTheTopLevel(drafts), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(parentOf(drafts)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a new folder that is hidden, trashed, below trash, a file, the root or absent answers alike")
  void aNewFolderTheCallerMayNotSeeAnswersLikeAnAbsentIdAndIsPointedAt() {
    fixtures.insertChildren(archive, "kind_rank, name", "(0, 'Hidden'), (0, 'Binned'), (1, 'file.txt')");
    long hidden = fixtures.idOf(ACME, "Hidden");
    long binned = fixtures.idOf(ACME, "Binned");
    fixtures.insertChildren(binned, "kind_rank, name", "(0, 'Below')");
    long belowTrash = fixtures.idOf(ACME, "Below");
    long file = fixtures.idOf(ACME, "file.txt");
    fixtures.writePolicy(hidden, EVERYONE, LEVEL_NONE);
    fixtures.trash(binned);

    for (long unseen : List.of(hidden, binned, belowTrash, file, root, folderOfGlobex(), 999_999L)) {
      moveOf(report, unseen)
          .expectStatus().isNotFound()
          .expectBody()
          .jsonPath("$.type").isEqualTo(ITEM_NOT_FOUND)
          .jsonPath("$.errors.length()").isEqualTo(1)
          .jsonPath("$.errors[0].pointer").isEqualTo("/parentId");
    }

    changeOf(report, "{\"parentId\": \"no-such-id\"}")
        .expectStatus().isNotFound()
        .expectBody().jsonPath("$.errors[0].pointer").isEqualTo("/parentId");

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a hidden item, a trashed one, the root and an absent id answer alike, and nothing is moved")
  void whatTheCallerMayNotSeeAnswersLikeAnAbsentId() {
    fixtures.writePolicy(drafts, EVERYONE, LEVEL_NONE);
    fixtures.trash(report);

    for (long unseen : List.of(drafts, report, root, 999_999L)) {
      moveOf(unseen, archive)
          .expectStatus().isNotFound()
          .expectBody()
          .jsonPath("$.type").isEqualTo(ITEM_NOT_FOUND)
          .jsonPath("$.errors").doesNotExist();
    }

    assertThat(parentOf(drafts)).isEqualTo(projects);
    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a moved item keeps its own policy; one without takes its access from the folder it is now in")
  void aMovedItemWithoutAPolicyTakesItsAccessFromTheNewFolder() {
    fixtures.writePolicy(archive, attributesOf(ALICE), LEVEL_DELETE);
    fixtures.writePolicy(drafts, EVERYONE, LEVEL_DELETE);

    movedTo(report, archive);
    movedTo(drafts, archive);

    expectProblem(client, itemPath(report), heidi(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    client.mutateWith(heidi()).get().uri(itemPath(drafts)).exchange().expectStatus().isOk();
  }

  @Test
  @DisplayName("a move that would hide the item from the caller, who reached it as its folder's owner, is refused")
  void aMoveThatWouldHideTheItemFromTheCallerIsRefused() {
    fixtures.run("update node set owner = '%s' where node_id = %d".formatted(ALICE, projects));
    fixtures.writePolicy(report, EVERYONE, LEVEL_NONE);

    expectProblem(moveOf(report, archive), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("If-Match naming the item's current tag moves it; a tag it no longer has changes nothing")
  void ifMatchMovesOnlyTheItemTheCallerRead() {
    expectProblem(conditionalMoveOf(report, archive, A_TAG_OF_NO_ITEM),
        HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
    assertThat(parentOf(report)).isEqualTo(projects);

    String currentTag = currentTagOf(client, report, alice());

    conditionalMoveOf(report, archive, currentTag).expectStatus().isOk();
    assertThat(parentOf(report)).isEqualTo(archive);
  }

  @Test
  @DisplayName("an item changed while its conditional move waits for the row fails the precondition and stays")
  void anItemChangedWhileItsConditionalMoveWaitsStays() {
    String renamedByAnother = "update node set name = 'theirs.pdf' where node_id = " + report;
    String tagTheCallerRead = currentTagOf(client, report, alice());

    expectOnceTheOtherCommitted(
        renamedByAnother, () -> conditionalMoveOf(report, archive, tagTheCallerRead), HttpStatus.PRECONDITION_FAILED);

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("an item, or the new folder, trashed while the move waits for its row is no longer found")
  void whatIsTrashedWhileTheMoveWaitsIsNoLongerFound() {
    String itemTrashed = trashing(report);

    expectOnceTheOtherCommitted(itemTrashed, () -> moveOf(report, archive), HttpStatus.NOT_FOUND);
    fixtures.run("update node set deleted_at = null where node_id = " + report);

    String newFolderTrashed = trashing(archive);

    expectOnceTheOtherCommitted(newFolderTrashed, () -> moveOf(report, archive), HttpStatus.NOT_FOUND);

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a policy lowered inside a folder while its move waits for the row leaves the folder where it is")
  void aPolicyLoweredInsideWhileTheMoveWaitsLeavesTheFolderWhereItIs() {
    expectOnceTheOtherRolledBack(
        rowHeldAsAnUpdateHoldsIt(drafts),
        fixtures.policyWritten(notes, EVERYONE, LEVEL_WRITE),
        () -> moveOf(drafts, archive));

    assertThat(parentOf(drafts)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a policy lowered on the new folder while the move waits for another's uncommitted item of that name")
  void aPolicyLoweredOnTheNewFolderWhileTheMoveWaitsForTheNameLeavesTheItemWhereItIs() {
    String sameNameByAnother = """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 1, 'report.pdf', 'seed', 'seed')
        """.formatted(archive);

    expectOnceTheOtherRolledBack(
        sameNameByAnother, fixtures.policyWritten(archive, EVERYONE, LEVEL_READ), () -> moveOf(report, archive));

    assertThat(parentOf(report)).isEqualTo(projects);
  }

  @Test
  @DisplayName("a folder move waits for the company's other folder move and is judged by where that one left the tree")
  void aFolderMoveIsJudgedByWhereTheOtherMoveLeftTheTree() {
    String archiveMovedIntoNotes = """
        do $$
        begin
          perform pg_advisory_xact_lock(1);
          update node set parent_id = %d where node_id = %d;
        end
        $$
        """.formatted(notes, archive);

    expectOnceTheOtherCommitted(archiveMovedIntoNotes, () -> moveOf(projects, old), HttpStatus.CONFLICT);

    assertThat(parentOf(projects)).isEqualTo(root);
  }

  @Test
  @DisplayName("a folder created inside one being moved is judged by the depth the move leaves it at")
  void aFolderCreatedInsideOneBeingMovedIsJudgedByItsNewDepth() {
    int greatestDepth = folders.greatestDepth();
    seedAChainOfFoldersBelow(old, greatestDepth);
    long roomForTwoLevels = fixtures.idOf(ACME, "depth-" + (greatestDepth - 2));

    String draftsMovedAsDeepAsTheyFit = """
        do $$
        begin
          perform pg_advisory_xact_lock(1);
          update node set parent_id = %d where node_id = %d;
        end
        $$
        """.formatted(roomForTwoLevels, drafts);

    expectOnceTheOtherCommitted(
        draftsMovedAsDeepAsTheyFit, () -> folderCreatedIn(notes), HttpStatus.UNPROCESSABLE_CONTENT);
  }

  @RepeatedTest(5)
  @DisplayName("of two crossing moves at once, each into a folder below the other, exactly one succeeds")
  void ofTwoCrossingMovesExactlyOneSucceeds() {
    Mono<HttpStatus> projectsBelowArchive = statusOnceAnswered(() -> moveOf(projects, old));
    Mono<HttpStatus> archiveBelowProjects = statusOnceAnswered(() -> moveOf(archive, notes));

    expectAnswerThat(
        Mono.zip(projectsBelowArchive, archiveBelowProjects),
        answers -> assertThat(List.of(answers.getT1(), answers.getT2()))
            .containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT));

    assertThat(itemsReachedFromTheRoot()).isEqualTo(8);
  }

  private void expectOnceTheOtherCommitted(
      String heldStatement, Callable<WebTestClient.ResponseSpec> move, HttpStatus expectedStatus) {
    Mono<HttpStatus> moveStatus = fixtures.answeredOnceTheOtherCommitted(heldStatement, () -> statusOf(move.call()));

    expectAnswer(moveStatus, expectedStatus);
  }

  private void expectOnceTheOtherRolledBack(
      String heldStatement, Mono<Void> policyLowered, Callable<WebTestClient.ResponseSpec> move) {
    Mono<HttpStatus> moveStatus = fixtures.answeredOnceTheOtherRolledBack(
        heldStatement, policyLowered, () -> statusOf(move.call()));

    expectAnswer(moveStatus, HttpStatus.FORBIDDEN);
  }

  private static Mono<HttpStatus> statusOnceAnswered(Callable<WebTestClient.ResponseSpec> move) {
    return Mono.fromCallable(() -> statusOf(move.call()))
        .subscribeOn(Schedulers.boundedElastic());
  }

  private Item movedTo(long itemId, long folderId) {
    Item moved = moveOf(itemId, folderId)
        .expectStatus().isOk()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(moved);
  }

  private WebTestClient.ResponseSpec folderCreatedIn(long folderId) {
    return client.mutateWith(alice()).post().uri(childrenPath(folderId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\": \"Deeper\"}")
        .exchange();
  }

  private WebTestClient.ResponseSpec moveOf(long itemId, long folderId) {
    return changeOf(itemId, intoFolder(folderId));
  }

  private WebTestClient.ResponseSpec moveToTheTopLevel(long itemId) {
    return changeOf(itemId, "{\"parentId\": null}");
  }

  private WebTestClient.ResponseSpec conditionalMoveOf(long itemId, long folderId, String ifMatch) {
    return changeRequest(itemId, intoFolder(folderId))
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .exchange();
  }

  private WebTestClient.ResponseSpec changeOf(long itemId, String patch) {
    return changeRequest(itemId, patch).exchange();
  }

  private WebTestClient.RequestHeadersSpec<?> changeRequest(long itemId, String patch) {
    return client.mutateWith(alice()).patch().uri(itemPath(itemId))
        .contentType(MERGE_PATCH)
        .bodyValue(patch);
  }

  private static String intoFolder(long folderId) {
    return "{\"parentId\": \"%s\"}".formatted(wireIdOf(folderId));
  }

  private long parentOf(long itemId) {
    return fixtures.longSelectedBy("select parent_id from node where node_id = " + itemId, Map.of());
  }

  private long itemsReachedFromTheRoot() {
    return fixtures.longSelectedBy("""
        with recursive reached as (
          select node_id from node where node_id = %d
          union
          select child.node_id from node child join reached above on child.parent_id = above.node_id
        )
        select count(*) from reached
        """.formatted(root), Map.of());
  }

  private long folderOfGlobex() {
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy(GLOBEX);
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select company_id, %d, 0, 'Plans', 'seed', 'seed' from company where alias = 'globex'
        """.formatted(fixtures.rootOf(GLOBEX)));

    return fixtures.idOf(GLOBEX, "Plans");
  }

  // Old is at depth 2, so its first subfolder is at depth 3.
  private void seedAChainOfFoldersBelow(long folderAtDepthTwo, int greatestDepth) {
    fixtures.run("""
        do $$
        declare
          parent bigint := %d;
        begin
          for depth in 3..%d loop
            insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
            values (1, parent, 0, 'depth-' || depth, 'seed', 'seed')
            returning node_id into parent;
          end loop;
        end
        $$
        """.formatted(folderAtDepthTwo, greatestDepth));
  }
}

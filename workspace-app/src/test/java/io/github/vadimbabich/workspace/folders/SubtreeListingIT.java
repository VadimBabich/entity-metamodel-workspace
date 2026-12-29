package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.descendantsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.everyPageOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.LogCapture.keyValueOf;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CURSOR_OF_ANOTHER_QUERY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_CURSOR;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.SUBTREE_READS_AT_CAPACITY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TOO_MANY_SUBTREE_READS;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static io.github.vadimbabich.workspace.support.TestCallers.heidi;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodeKind;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Readable;
import io.r2dbc.spi.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The paged subtree: everything below a folder that browsing reaches")
class SubtreeListingIT {

  private static final String SERVER_ERROR_LOGGERS = "io.github.vadimbabich.workspace.web.error";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  @Autowired
  SubtreeReadLimits subtreeReads;

  @Autowired
  ConnectionFactory applicationConnections;

  private long projects;
  private long alpha;
  private long deep;
  private long closed;
  private long sharedInClosed;

  @BeforeEach
  void seedATreeWithAClosedAndATrashedFolder() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    insertInto(projects, """
        (0, 'Alpha', 0, null),
        (0, 'Closed', 0, null),
        (0, 'Gone', 0, now()),
        (1, 'old.txt', 10, now()),
        (1, 'readme.txt', 300, null)
        """);
    alpha = fixtures.idOf(ACME, "Alpha");
    closed = fixtures.idOf(ACME, "Closed");
    insertInto(alpha, "(0, 'Deep', 0, null), (1, 'alpha.txt', 200, null)");
    deep = fixtures.idOf(ACME, "Deep");
    insertInto(deep, "(1, 'deep-note.txt', 100, null)");
    insertInto(closed, "(1, 'shared.txt', 50, null)");
    sharedInClosed = fixtures.idOf(ACME, "shared.txt");
    insertInto(fixtures.idOf(ACME, "Gone"), "(1, 'survivor.txt', 5, null)");

    fixtures.writePolicy(closed, "{}", 0);
    fixtures.writePolicy(sharedInClosed, attributesOf(ALICE), 2);
    fixtures.writePolicy(deep, attributesOf(ALICE), 4);
  }

  @Test
  @DisplayName("lists the items at every depth, folders first across the subtree, each with its parent")
  void listsTheItemsAtEveryDepthFoldersFirstEachWithItsParent() {
    NodePage subtree = pageAt(client, descendantsPath(projects), alice());

    assertThat(subtree.getItems()).extracting(Node::getName, Node::getParentId).containsExactly(
        tuple("Alpha", wireIdOf(projects)),
        tuple("Deep", wireIdOf(alpha)),
        tuple("alpha.txt", wireIdOf(alpha)),
        tuple("deep-note.txt", wireIdOf(deep)),
        tuple("readme.txt", wireIdOf(projects)));
    assertThat(subtree.getNextCursor()).isNull();
  }

  static Stream<JwtMutator> callersOfDifferentReach() {
    return Stream.of(alice(), heidi(), holdingOnly(alice(), "list"), holdingOnly(heidi(), "list", "read"));
  }

  @ParameterizedTest
  @MethodSource("callersOfDifferentReach")
  @DisplayName("holds exactly the items, with the capabilities, that walking the children listings reaches")
  void holdsExactlyWhatWalkingTheChildrenListingsReaches(JwtMutator caller) {
    List<Node> reachedByBrowsing = new ArrayList<>();
    collectByBrowsing(wireIdOf(projects), caller, reachedByBrowsing);

    List<Node> subtree = everyPageOf(client, descendantsPath(projects), caller);

    assertThat(subtree)
        .usingRecursiveFieldByFieldElementComparator()
        .containsExactlyInAnyOrderElementsOf(reachedByBrowsing);
  }

  @Test
  @DisplayName("leaves out an item the caller can see below a folder the caller may not list")
  void leavesOutAVisibleItemBelowAFolderTheCallerMayNotList() {
    StepVerifier.create(visibilityToAliceOf(sharedInClosed)).expectNext(true).verifyComplete();

    List<Node> subtree = everyPageOf(client, descendantsPath(projects), alice());

    assertThat(subtree).extracting(Node::getName).isNotEmpty().doesNotContain("Closed", "shared.txt");
  }

  @Test
  @DisplayName("does not descend into a folder granted to another caller alone")
  void doesNotDescendIntoAFolderGrantedToAnotherCallerAlone() {
    List<Node> heidisSubtree = everyPageOf(client, descendantsPath(projects), heidi());

    assertThat(heidisSubtree).extracting(Node::getName).containsExactly("Alpha", "alpha.txt", "readme.txt");
  }

  @Test
  @DisplayName("leaves out a trashed item and everything below a trashed folder")
  void leavesOutATrashedItemAndEverythingBelowATrashedFolder() {
    List<Node> subtree = everyPageOf(client, descendantsPath(projects), alice());

    assertThat(subtree).extracting(Node::getName).isNotEmpty().doesNotContain("Gone", "survivor.txt", "old.txt");
  }

  @Test
  @DisplayName("a search by name does not find a live item below a trashed folder")
  void aSearchByNameDoesNotFindALiveItemBelowATrashedFolder() {
    fixtures.run("update node set name = 'deep-note-below-trash.txt' where name = 'survivor.txt'");

    NodePage found = pageAt(client, descendantsPath(projects) + "?q=deep-note", alice());

    assertThat(found.getItems()).extracting(Node::getName)
        .contains("deep-note.txt")
        .doesNotContain("deep-note-below-trash.txt");
  }

  @Test
  @DisplayName("a search by metadata does not find a live item below a trashed folder")
  void aSearchByMetadataDoesNotFindALiveItemBelowATrashedFolder() {
    fixtures.run("""
        update node set user_metadata = '{"project": "apollo"}' where name in ('survivor.txt', 'deep-note.txt')
        """);

    NodePage found = pageAt(client, descendantsPath(projects) + "?metadata=project:apollo", alice());

    assertThat(found.getItems()).extracting(Node::getName).containsExactly("deep-note.txt");
  }

  @Test
  @DisplayName("pages through the subtree with the cursor, each item once and in order")
  void pagesThroughTheSubtreeEachItemOnceAndInOrder() {
    List<Node> pagedByTwo = everyPageOf(client, descendantsPath(projects) + "?limit=2", alice());

    assertThat(pagedByTwo).extracting(Node::getName)
        .containsExactly("Alpha", "Deep", "alpha.txt", "deep-note.txt", "readme.txt");
  }

  @Test
  @DisplayName("a later page walks the subtree once: its cursor's item is checked by id, not by a second walk")
  void aLaterPageWalksTheSubtreeOnce() {
    String cursor = pageAt(client, descendantsPath(projects) + "?limit=2", alice()).getNextCursor();

    try (StatementLog statementLog = StatementLog.open()) {
      pageAt(client, descendantsPath(projects) + "?limit=2&cursor=" + cursor, alice());

      assertThat(statementLog.selectsOn("subtree_permission")).hasSize(1);
    }
  }

  @Test
  @DisplayName("every application connection starts with the configured statement timeout")
  void everyApplicationConnectionStartsWithAStatementTimeout() {
    Mono<String> statementTimeout = Mono.usingWhen(
        applicationConnections.create(), SubtreeListingIT::statementTimeoutOf, Connection::close);

    StepVerifier.create(statementTimeout)
        .expectNext("5s")
        .verifyComplete();
  }

  @Test
  @Timeout(45)
  @DisplayName("a subtree read stuck behind a lock is ended by the server: it answers 500 and gives its slot back")
  void aSubtreeReadStuckBehindALockIsEndedByTheServer() {
    WebTestClient patientClient = client.mutate().responseTimeout(Duration.ofSeconds(40)).build();
    fixtures.sql("""
            do $$ begin lock table node in access exclusive mode; perform pg_sleep(60); end $$
            """)
        .then()
        .toFuture();
    awaitTheLockOnNode();

    try {
      patientClient.mutateWith(alice()).get().uri(descendantsPath(projects)).exchange()
          .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
          .expectHeader().doesNotExist(HttpHeaders.RETRY_AFTER);
    } finally {
      releaseTheLockOnNode();
    }

    NodePage admittedAfterTheStuckRead = pageAt(client, descendantsPath(projects), alice());

    assertThat(admittedAfterTheStuckRead.getItems()).isNotEmpty();
  }

  @Test
  @DisplayName("a cursor whose item was trashed since answers invalid-cursor")
  void aCursorWhoseItemWasTrashedSinceAnswersInvalidCursor() {
    String cursorAfterDeep = pageAt(client, descendantsPath(projects) + "?limit=2", alice()).getNextCursor();
    fixtures.trash(deep);

    expectRefusal(client, descendantsPath(projects) + "?limit=2&cursor=" + cursorAfterDeep, alice(), INVALID_CURSOR);
  }

  @Test
  @DisplayName("sorts across folders: the largest file of the subtree comes first among the files")
  void sortsAcrossFolders() {
    NodePage bySizeDescending = pageAt(client, descendantsPath(projects) + "?sort=-size", alice());

    assertThat(bySizeDescending.getItems()).extracting(Node::getName)
        .containsExactly("Alpha", "Deep", "readme.txt", "alpha.txt", "deep-note.txt");
  }

  @Test
  @DisplayName("filters and searches across folders")
  void filtersAndSearchesAcrossFolders() {
    NodePage smallFiles = pageAt(client, descendantsPath(projects) + "?sizeLte=200", alice());
    NodePage byName = pageAt(client, descendantsPath(projects) + "?q=deep-note", alice());

    assertThat(smallFiles.getItems()).extracting(Node::getName).containsExactly("alpha.txt", "deep-note.txt");
    assertThat(byName.getItems()).extracting(Node::getName).contains("deep-note.txt").doesNotContain("readme.txt");
  }

  @Test
  @DisplayName("a cursor of the children listing belongs to another query here, and the reverse")
  void aCursorOfTheChildrenListingBelongsToAnotherQuery() {
    String childrenCursor = pageAt(client, childrenPath(projects) + "?limit=1", alice()).getNextCursor();
    String subtreeCursor = pageAt(client, descendantsPath(projects) + "?limit=1", alice()).getNextCursor();

    for (String mismatched : List.of(
        descendantsPath(projects) + "?limit=1&cursor=" + childrenCursor,
        childrenPath(projects) + "?limit=1&cursor=" + subtreeCursor)) {
      expectRefusal(client, mismatched, alice(), CURSOR_OF_ANOTHER_QUERY);
    }
  }

  @Test
  @DisplayName("a folder the caller may not list, a file and an unknown id answer item-not-found")
  void aFolderTheCallerMayNotListAFileAndAnUnknownIdAnswerItemNotFound() {
    long aFile = fixtures.idOf(ACME, "readme.txt");

    for (long notAListableFolder : List.of(closed, aFile, 9_000_000_000L)) {
      client.mutateWith(alice()).get().uri(descendantsPath(notAListableFolder)).exchange()
          .expectStatus().isNotFound()
          .expectBody().jsonPath("$.type").isEqualTo(ITEM_NOT_FOUND);
    }
  }

  @Test
  @DisplayName("is refused without a token, and without the list role")
  void isRefusedWithoutATokenAndWithoutTheListRole() {
    client.get().uri(descendantsPath(projects)).exchange().expectStatus().isUnauthorized();
    client.mutateWith(holdingOnly(alice(), "read")).get().uri(descendantsPath(projects)).exchange()
        .expectStatus().isForbidden();
  }

  @Test
  @DisplayName("a caller's second subtree read at once answers 429 with Retry-After, and other reads go on")
  void aCallersSecondSubtreeReadAtOnceAnswersTooManyRequests() {
    pageAt(client, descendantsPath(projects), alice());
    Sinks.One<String> alicesReadInFlight = Sinks.one();
    subtreeReads.admitted(fixtures.appUserIdOf(ACME, ALICE), alicesReadInFlight.asMono()).toFuture();

    try {
      client.mutateWith(alice()).get().uri(descendantsPath(projects)).exchange()
          .expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
          .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "2")
          .expectBody().jsonPath("$.type").isEqualTo(TOO_MANY_SUBTREE_READS);
      pageAt(client, childrenPath(projects), alice());
      pageAt(client, descendantsPath(projects), heidi());
    } finally {
      alicesReadInFlight.tryEmitValue("ended");
    }

    pageAt(client, descendantsPath(projects), alice());
  }

  @Test
  @DisplayName("a subtree read beyond the instance's three at once answers 503 with Retry-After")
  void aSubtreeReadBeyondTheInstancesLimitAnswersServiceUnavailable() {
    withTheInstanceAtCapacity(() -> client.mutateWith(alice()).get().uri(descendantsPath(projects)).exchange()
        .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "2")
        .expectBody().jsonPath("$.type").isEqualTo(SUBTREE_READS_AT_CAPACITY));

    pageAt(client, descendantsPath(projects), alice());
  }

  @Test
  @DisplayName("a subtree read refused at the instance's capacity writes one WARN line with its code and no stack trace")
  void aSubtreeReadRefusedAtCapacityWritesOneWarningLine() {
    try (LogCapture serverErrorLog = LogCapture.open(SERVER_ERROR_LOGGERS, Level.INFO)) {
      withTheInstanceAtCapacity(() -> client.mutateWith(alice()).get().uri(descendantsPath(projects)).exchange()
          .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

      List<ILoggingEvent> serverErrorLines = serverErrorLog.events();

      assertThat(serverErrorLines).hasSize(1);
      assertThat(serverErrorLines.getFirst().getLevel()).isEqualTo(Level.WARN);
      assertThat(keyValueOf(serverErrorLines.getFirst(), "error.code")).isEqualTo("subtree-reads-at-capacity");
      assertThat(serverErrorLines.getFirst().getKeyValuePairs())
          .extracting(keyValuePair -> keyValuePair.key)
          .doesNotContain("error.stack_trace");
    }
  }

  private void withTheInstanceAtCapacity(Runnable refusedRead) {
    List<Sinks.One<String>> readsInFlight = new ArrayList<>();

    for (long otherCaller : List.of(-1L, -2L, -3L)) {
      Sinks.One<String> readInFlight = Sinks.one();
      subtreeReads.admitted(otherCaller, readInFlight.asMono()).toFuture();
      readsInFlight.add(readInFlight);
    }

    try {
      refusedRead.run();
    } finally {
      for (Sinks.One<String> readInFlight : readsInFlight) {
        readInFlight.tryEmitValue("ended");
      }
    }
  }

  private void collectByBrowsing(String folderId, JwtMutator caller, List<Node> reached) {
    for (Node child : everyPageOf(client, childrenPath(folderId), caller)) {
      reached.add(child);

      if (child.getKind() == NodeKind.FOLDER && child.getCapabilities().getList()) {
        collectByBrowsing(child.getId(), caller, reached);
      }
    }
  }

  private Mono<Boolean> visibilityToAliceOf(long nodeId) {
    CallerSettings aliceOfAcme = new CallerSettings(ALICE, 1, attributesOf(ALICE), 5, false);

    return callers.readAs(aliceOfAcme,
            "select visible from acl.node_permission where node_id = " + nodeId,
            row -> Objects.requireNonNull(row.get(0, Boolean.class)))
        .single();
  }

  private void insertInto(long parentId, String rowsOfKindNameSizeAndTrashTime) {
    fixtures.insertChildren(parentId, "kind_rank, name, size_bytes, deleted_at", rowsOfKindNameSizeAndTrashTime);
  }

  private void awaitTheLockOnNode() {
    fixtures.sql("""
            select 1 from pg_locks
            where relation = 'node'::regclass and mode = 'AccessExclusiveLock' and granted
            """)
        .fetch()
        .first()
        .repeatWhenEmpty(attempts -> attempts.delayElements(Duration.ofMillis(50)))
        .block(Duration.ofSeconds(5));
  }

  private void releaseTheLockOnNode() {
    fixtures.run("""
        select pg_cancel_backend(pid) from pg_locks
        where relation = 'node'::regclass and mode = 'AccessExclusiveLock' and granted
        """);
  }

  private static Mono<String> statementTimeoutOf(Connection connection) {
    Statement timeoutQuery = connection.createStatement("select current_setting('statement_timeout')");

    return Mono.from(timeoutQuery.execute())
        .flatMap(execution -> Mono.from(execution.map(SubtreeListingIT::firstTextIn)));
  }

  private static String firstTextIn(Readable row) {
    return Objects.requireNonNull(row.get(0, String.class));
  }
}

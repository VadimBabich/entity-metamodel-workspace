package io.github.vadimbabich.workspace.audit;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_WRITE;
import static io.github.vadimbabich.workspace.support.ListingRequests.MERGE_PATCH;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.policiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.ClientTrace;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;

@WorkspaceIntegrationTest
@DisplayName("Audit records of writes through the API")
class WrittenThroughTheApiIT {

  private static final byte[] TEXT = "meeting notes".getBytes(StandardCharsets.UTF_8);
  private static final byte[] PDF = "%PDF-1.7\n%notes".getBytes(StandardCharsets.UTF_8);

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long projects;

  @BeforeEach
  void seedAFolderAndForgetHowItWasWritten() {
    projects = fixtures.seedAcmeWithFolder("Projects");

    fixtures.forgetRecordedChanges();
  }

  @Test
  @DisplayName("a created folder is recorded once, under the caller and the trace of the request")
  void aCreatedFolderIsRecordedUnderTheCallerAndTheRequestsTrace() {
    client.mutateWith(alice()).post().uri(childrenPath(projects))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .bodyValue(Map.of("name", "Drafts"))
        .exchange()
        .expectStatus().isCreated();

    long drafts = fixtures.idOf(ACME, "Drafts");

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).hasSize(1);

          RecordedChange creation = recordedChanges.getFirst();
          assertThat(creation.actor()).isEqualTo(ALICE);
          assertThat(creation.requestId()).isEqualTo(ClientTrace.TRACE_ID);
          assertThat(creation.action()).isEqualTo("create");
          assertThat(creation.itemId()).isEqualTo(drafts);
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("an upload is recorded twice under the caller and the request's trace: the file and its first version")
  void anUploadIsRecordedAsTheFileAndItsVersion() {
    client.mutateWith(alice()).post().uri(filesPath(projects) + "?name=notes.txt")
        .header("traceparent", ClientTrace.TRACEPARENT)
        .bodyValue(TEXT)
        .exchange()
        .expectStatus().isCreated();

    long notes = fixtures.idOf(ACME, "notes.txt");

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThatFileAndVersionWereCreated(recordedChanges, notes))
        .verifyComplete();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("laterVersions")
  @DisplayName("a later version is recorded once, and its file too when the content type changes")
  void aLaterVersionIsRecordedWithTheChangeOfItsFile(
      String description, byte[] content, List<String> recordedSubjectsAndActions) {
    fixtures.insertChildren(
        projects, "kind_rank, name, media_kind, content_type", "(1, 'notes.txt', 5, 'text/plain')");
    long notes = fixtures.idOf(ACME, "notes.txt");
    fixtures.writeVersion(notes, "blob-of-the-notes", 1_024, "2026-01-01T10:00:00Z");
    fixtures.forgetRecordedChanges();

    client.mutateWith(alice()).put().uri(contentPath(notes))
        .header(HttpHeaders.IF_MATCH, "*")
        .bodyValue(content)
        .exchange()
        .expectStatus().isOk();

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges)
              .extracting(recordedChange -> recordedChange.subject() + " " + recordedChange.action())
              .containsExactlyInAnyOrderElementsOf(recordedSubjectsAndActions);
          assertThat(recordedChanges).extracting(RecordedChange::itemId).containsOnly(notes);
          assertThat(recordedChanges).extracting(RecordedChange::actor).containsOnly(ALICE);
        })
        .verifyComplete();
  }

  static Stream<Arguments> laterVersions() {
    return Stream.of(
        Arguments.of("the same content type", TEXT, List.of("version create")),
        Arguments.of("another content type", PDF, List.of("version create", "item update")));
  }

  @Test
  @DisplayName("a copy is recorded twice under the caller: the creation of the copy and of its version")
  void aCopyIsRecordedAsTheCreationOfTheCopyAndItsVersion() {
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf'), (0, 'Archive')");
    long report = fixtures.idOf(ACME, "report.pdf");
    long archive = fixtures.idOf(ACME, "Archive");
    fixtures.writeVersion(report, "blob-of-the-report", 1_024, "2026-01-01T10:00:00Z");
    fixtures.forgetRecordedChanges();

    client.mutateWith(alice()).post().uri(copiesPath(report))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .bodyValue(Map.of("parentId", wireIdOf(archive)))
        .exchange()
        .expectStatus().isCreated();

    long copy = fixtures.longSelectedBy(
        "select node_id from node where name = 'report.pdf' and parent_id = " + archive, Map.of());

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThatFileAndVersionWereCreated(recordedChanges, copy))
        .verifyComplete();
  }

  @Test
  @DisplayName("a rename is recorded once, under the caller and the trace of the request, with both names")
  void aRenameIsRecordedWithBothNames() {
    client.mutateWith(alice()).patch().uri(itemPath(projects))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("name", "Programmes"))
        .exchange()
        .expectStatus().isOk();

    JsonNode bothNames = json("{\"name\": {\"old\": \"Projects\", \"new\": \"Programmes\"}}");
    RecordedChange renaming = new RecordedChange(
        1L, ALICE, ClientTrace.TRACE_ID, "item", "update", projects, null, bothNames);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(renaming))
        .verifyComplete();
  }

  @Test
  @DisplayName("a move is recorded once, on the moved folder alone, with both parents")
  void aMoveIsRecordedWithBothParents() {
    long root = fixtures.rootOf(ACME);
    fixtures.insertChildren(root, "kind_rank, name", "(0, 'Archive')");
    long archive = fixtures.idOf(ACME, "Archive");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.pdf')");
    fixtures.forgetRecordedChanges();

    client.mutateWith(alice()).patch().uri(itemPath(projects))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .contentType(MERGE_PATCH)
        .bodyValue(Map.of("parentId", wireIdOf(archive)))
        .exchange()
        .expectStatus().isOk();

    JsonNode bothParents = json("{\"parent_id\": {\"old\": %d, \"new\": %d}}".formatted(root, archive));
    RecordedChange move = new RecordedChange(
        1L, ALICE, ClientTrace.TRACE_ID, "item", "update", projects, null, bothParents);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> assertThat(recordedChanges).containsExactly(move))
        .verifyComplete();
  }

  @Test
  @DisplayName("a replacement of policies is recorded once for each policy it removes, changes or adds, not for one kept")
  void aReplacementOfPoliciesIsRecordedForEachPolicyItChanges() {
    fixtures.ownedBy(projects, ALICE);
    fixtures.writePolicy(projects, EVERYONE, LEVEL_READ);
    fixtures.writePolicy(projects, attributesOf(HEIDI), LEVEL_WRITE);
    fixtures.writePolicy(projects, attributesOf("sub-kept"), LEVEL_READ);
    fixtures.forgetRecordedChanges();

    client.mutateWith(alice()).put().uri(policiesPath(projects))
        .header("traceparent", ClientTrace.TRACEPARENT)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""
            {"policies": [
              {"attributes": {}, "level": "LIST"},
              {"attributes": {"subject": "sub-kept"}, "level": "READ"},
              {"attributes": {"subject": "sub-added"}, "level": "DELETE"}]}
            """)
        .exchange()
        .expectStatus().isOk();

    JsonNode heidisRemoved = json("""
        {"attributes": {"old": {"sub": "sub-heidi"}, "new": null}, "level": {"old": 3, "new": null}}
        """);
    JsonNode everyonesLowered = json("{\"level\": {\"old\": 2, \"new\": 1}}");
    JsonNode oneAdded = json("""
        {"attributes": {"old": null, "new": {"sub": "sub-added"}}, "level": {"old": null, "new": 4}}
        """);

    StepVerifier.create(RecordedChange.allIn(fixtures))
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::action).containsExactly("delete", "update", "create");
          assertThat(recordedChanges).extracting(RecordedChange::changes)
              .containsExactly(heidisRemoved, everyonesLowered, oneAdded);
          assertThat(recordedChanges).allSatisfy(recordedChange -> {
            assertThat(recordedChange.actor()).isEqualTo(ALICE);
            assertThat(recordedChange.requestId()).isEqualTo(ClientTrace.TRACE_ID);
            assertThat(recordedChange.subject()).isEqualTo("policy");
            assertThat(recordedChange.itemId()).isEqualTo(projects);
          });
        })
        .verifyComplete();
  }

  private static void assertThatFileAndVersionWereCreated(List<RecordedChange> recordedChanges, long fileId) {
    assertThat(recordedChanges).extracting(RecordedChange::subject).containsExactlyInAnyOrder("item", "version");
    assertThat(recordedChanges).allSatisfy(creation -> {
      assertThat(creation.action()).isEqualTo("create");
      assertThat(creation.itemId()).isEqualTo(fileId);
      assertThat(creation.actor()).isEqualTo(ALICE);
      assertThat(creation.requestId()).isEqualTo(ClientTrace.TRACE_ID);
    });
  }
}

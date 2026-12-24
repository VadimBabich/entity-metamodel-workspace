package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_LIST;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CONTENT_MISSING;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.RANGE_NOT_SATISFIABLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.FileVersion;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("Downloading a file")
class FileDownloadIT {

  private static final String DIGITS = "0123456789";
  private static final String PDF = "%PDF-1.7\n%first";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  private long projects;
  private long file;
  private String fileTag;

  @BeforeEach
  void uploadAFile() {
    projects = fixtures.seedAcmeWithFolder("Projects");
    Item uploaded = uploaded("digits.txt", DIGITS);
    file = WireIdentifiers.storedIdOf(uploaded.getId());
    fileTag = "\"" + uploaded.getVersion() + "\"";
  }

  @Test
  void theWholeContentComesWithItsDescription() {
    download(contentPath(file))
        .expectStatus().isOk()
        .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "text/plain")
        .expectHeader().valueEquals(HttpHeaders.CONTENT_LENGTH, DIGITS.length())
        .expectHeader().valueEquals(HttpHeaders.ETAG, fileTag)
        .expectHeader().valueEquals(HttpHeaders.ACCEPT_RANGES, "bytes")
        .expectHeader().valueEquals("Repr-Digest", "sha-256=:hNiYd/DUBB77a/kaFvAkjy/Vc+avBcGflr7bn4gveII=:")
        .expectBody(String.class).isEqualTo(DIGITS);
  }

  @Test
  @DisplayName("the content runs nothing, is framed nowhere, and is revalidated before the caller's cache shows it")
  void theContentIsServedDefensively() {
    download(contentPath(file))
        .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
        .expectHeader().valueEquals("Content-Security-Policy", "sandbox; frame-ancestors 'none'")
        .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, no-cache")
        .expectHeader().doesNotExist(HttpHeaders.PRAGMA)
        .expectHeader().doesNotExist(HttpHeaders.EXPIRES);
  }

  @ParameterizedTest
  @DisplayName("only types a browser shows without running them are offered for display")
  @CsvSource(delimiter = '|', textBlock = """
      digits.txt | 0123                                                          | inline
      paper.pdf  | %PDF-1.7                                                      | inline
      page.html  | <html><script>1</script></html>                               | attachment
      image.svg  | <?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg"/> | attachment
      table.csv  | a,b                                                           | attachment
      """)
  void onlyInertTypesAreShownInline(String name, String content, String disposition) {
    fixtures.seedAcmeWithFolder("Inbox");
    projects = fixtures.idOf(ACME, "Inbox");

    Item uploaded = uploaded(name, content);

    download(contentPath(WireIdentifiers.storedIdOf(uploaded.getId())))
        .expectStatus().isOk()
        .expectHeader().value(
            HttpHeaders.CONTENT_DISPOSITION, header -> assertThat(header).startsWith(disposition + ";"));
  }

  @Test
  @DisplayName("a page declared as a picture is an attachment of its real type; a picture is shown")
  void aDeclaredTypeDoesNotDecideWhatIsShown() {
    byte[] picture = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    byte[] page = "<html><script>1</script></html>".getBytes(StandardCharsets.UTF_8);

    Item uploadedPicture = uploaded("picture", picture);
    download(contentPath(WireIdentifiers.storedIdOf(uploadedPicture.getId())))
        .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "image/png")
        .expectHeader().value(HttpHeaders.CONTENT_DISPOSITION, header -> assertThat(header).startsWith("inline;"));

    Item uploadedPage = uploaded("page.png", page);
    download(contentPath(WireIdentifiers.storedIdOf(uploadedPage.getId())))
        .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "text/html")
        .expectHeader().value(HttpHeaders.CONTENT_DISPOSITION, header -> assertThat(header).startsWith("attachment;"));
  }

  @Test
  void theFilesNameTravelsEncoded() {
    Item uploaded = uploaded("Über \"Q1\"; x=1.txt", DIGITS);

    download(contentPath(WireIdentifiers.storedIdOf(uploaded.getId())))
        .expectHeader().value(HttpHeaders.CONTENT_DISPOSITION, header -> assertThat(header)
            .contains("filename*=UTF-8''%C3%9Cber%20%22Q1%22%3B%20x%3D1.txt")
            .isASCII());
  }

  @ParameterizedTest
  @CsvSource({
      "bytes=0-4, 01234, bytes 0-4/10", "bytes=7-, 789, bytes 7-9/10", "bytes=-3, 789, bytes 7-9/10",
      "bytes=8-99, 89, bytes 8-9/10", "bytes=-99, 0123456789, bytes 0-9/10"})
  void aRangeIsAnsweredAlone(String range, String part, String contentRange) {
    client.mutateWith(alice()).get().uri(contentPath(file)).header(HttpHeaders.RANGE, range).exchange()
        .expectStatus().isEqualTo(HttpStatus.PARTIAL_CONTENT)
        .expectHeader().valueEquals(HttpHeaders.CONTENT_RANGE, contentRange)
        .expectHeader().valueEquals(HttpHeaders.CONTENT_LENGTH, part.length())
        .expectHeader().valueEquals(HttpHeaders.ETAG, fileTag)
        .expectBody(String.class).isEqualTo(part);
  }

  @ParameterizedTest
  @DisplayName("several ranges, another unit and a malformed value are answered with the whole content")
  @ValueSource(strings = {"bytes=0-1,4-5", "lines=0-1", "bytes=5-2", "bytes=x", "nonsense"})
  void anUnsupportedRangeIsIgnored(String range) {
    client.mutateWith(alice()).get().uri(contentPath(file)).header(HttpHeaders.RANGE, range).exchange()
        .expectStatus().isOk()
        .expectBody(String.class).isEqualTo(DIGITS);
  }

  @ParameterizedTest
  @ValueSource(strings = {"bytes=10-", "bytes=99-100", "bytes=-0"})
  void aRangePastTheEndNamesTheSize(String range) {
    client.mutateWith(alice()).get().uri(contentPath(file)).header(HttpHeaders.RANGE, range).exchange()
        .expectStatus().isEqualTo(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
        .expectHeader().valueEquals(HttpHeaders.CONTENT_RANGE, "bytes */10")
        .expectHeader().doesNotExist(HttpHeaders.CONTENT_DISPOSITION)
        .expectBody().jsonPath("$.type").isEqualTo(RANGE_NOT_SATISFIABLE);
  }

  @Test
  void aRangeOfAnotherVersionIsAnsweredWithTheWhole() {
    client.mutateWith(alice()).get().uri(contentPath(file))
        .header(HttpHeaders.RANGE, "bytes=0-4").header(HttpHeaders.IF_RANGE, "\"0\"").exchange()
        .expectStatus().isOk()
        .expectBody(String.class).isEqualTo(DIGITS);

    client.mutateWith(alice()).get().uri(contentPath(file))
        .header(HttpHeaders.RANGE, "bytes=0-4").header(HttpHeaders.IF_RANGE, fileTag).exchange()
        .expectStatus().isEqualTo(HttpStatus.PARTIAL_CONTENT);
  }

  @Test
  @DisplayName("content the caller holds is confirmed without asking the store, also when a range is asked for")
  void contentTheCallerHoldsIsNotSentAgain() {
    removeTheBytesOf(file);

    client.mutateWith(alice()).get().uri(contentPath(file))
        .header(HttpHeaders.IF_NONE_MATCH, fileTag).header(HttpHeaders.RANGE, "bytes=0-4").exchange()
        .expectStatus().isNotModified()
        .expectHeader().valueEquals(HttpHeaders.ETAG, fileTag)
        .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, no-cache")
        .expectBody().isEmpty();
  }

  @Test
  @DisplayName("a HEAD request answers the same description without asking the store")
  void aHeadRequestAnswersTheDescription() {
    removeTheBytesOf(file);

    client.mutateWith(alice()).head().uri(contentPath(file)).header(HttpHeaders.RANGE, "bytes=0-4").exchange()
        .expectStatus().isOk()
        .expectHeader().valueEquals(HttpHeaders.CONTENT_LENGTH, DIGITS.length())
        .expectHeader().valueEquals(HttpHeaders.ETAG, fileTag)
        .expectBody().isEmpty();
  }

  @Test
  void anOlderVersionIsServedAsWhatItWas() {
    long firstVersion = versionIdOf(fileTag);
    FileVersion secondVersion = Objects.requireNonNull(
        client.mutateWith(alice()).put().uri(contentPath(file))
            .bodyValue(PDF.getBytes(StandardCharsets.UTF_8))
            .exchange()
            .expectStatus().isOk()
            .expectBody(FileVersion.class).returnResult().getResponseBody());

    download(contentPath(file))
        .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "application/pdf")
        .expectHeader().valueEquals(HttpHeaders.ETAG, "\"" + secondVersion.getId() + "\"")
        .expectBody(String.class).isEqualTo(PDF);
    download(contentPath(file, firstVersion))
        .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "text/plain")
        .expectHeader().valueEquals(HttpHeaders.ETAG, fileTag)
        .expectBody(String.class).isEqualTo(DIGITS);
  }

  @Test
  void whatIsNoVersionOfTheFileIsNotFound() {
    Item another = uploaded("another.txt", "abc");
    long versionOfAnother = WireIdentifiers.storedIdOf(Objects.requireNonNull(another.getVersion()));
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'empty.txt')");

    expectProblem(download(contentPath(file, versionOfAnother)), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(download(contentPath(projects)), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(download(contentPath(fixtures.idOf(ACME, "empty.txt"))), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  void aFileTheCallerMayOnlyListIsRefusedAndAHiddenOneNotFound() {
    long version = versionIdOf(fileTag);

    fixtures.ownedBy(file, "seed");
    fixtures.writePolicy(file, EVERYONE, LEVEL_LIST);
    expectProblem(download(contentPath(file)), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(download(contentPath(file, version)), HttpStatus.FORBIDDEN, PERMISSION_DENIED);

    fixtures.run("update acl.access_policy set level = %d where node_id = %d".formatted(LEVEL_NONE, file));
    expectProblem(download(contentPath(file)), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(download(contentPath(file, version)), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("a version whose bytes are gone is a problem of its own, with none of the file's headers")
  void aVersionWithoutBytesIsAProblemOfItsOwn() {
    removeTheBytesOf(file);

    WebTestClient.ResponseSpec response = download(contentPath(file));

    response.expectHeader().doesNotExist(HttpHeaders.CONTENT_DISPOSITION).expectHeader().doesNotExist(HttpHeaders.ETAG);
    expectProblem(response, HttpStatus.NOT_FOUND, CONTENT_MISSING);
  }

  @Test
  @DisplayName("a version stored without a type or digest is an attachment of unknown type")
  void aVersionStoredWithoutATypeIsAnAttachment() {
    fixtures.run("update version set content_type = null, media_kind = null");
    fixtures.run("update blob set sha256 = null");

    download(contentPath(file))
        .expectStatus().isOk()
        .expectHeader().valueEquals(HttpHeaders.CONTENT_TYPE, "application/octet-stream")
        .expectHeader().doesNotExist("Repr-Digest")
        .expectHeader().value(HttpHeaders.CONTENT_DISPOSITION, header -> assertThat(header).startsWith("attachment;"));
  }

  private Item uploaded(String name, String content) {
    return uploaded(name, content.getBytes(StandardCharsets.UTF_8));
  }

  // Every file is declared as a picture, which nothing may believe.
  private Item uploaded(String name, byte[] content) {
    Item uploaded = client.mutateWith(alice()).post()
        .uri(uri -> uri.path(filesPath(projects)).queryParam("name", "{name}").build(name))
        .contentType(MediaType.IMAGE_PNG)
        .bodyValue(content)
        .exchange()
        .expectStatus().isCreated()
        .expectBody(Item.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(uploaded);
  }

  private WebTestClient.ResponseSpec download(String path) {
    return client.mutateWith(alice()).get().uri(path).exchange();
  }

  private void removeTheBytesOf(long fileId) {
    String storageKey = fixtures.sql("""
            select storage_key from version join blob using (company_id, blob_id) where node_id = %d
            """.formatted(fileId))
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one()
        .block();

    storedObjects.remove(Objects.requireNonNull(storageKey));
  }

  private static long versionIdOf(String tag) {
    return Long.parseLong(tag.replace("\"", ""));
  }
}

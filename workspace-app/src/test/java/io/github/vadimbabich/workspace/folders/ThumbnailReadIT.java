package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_LIST;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.descendantsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.namesWalking;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.thumbnailPath;
import static io.github.vadimbabich.workspace.support.ProblemTypes.CONTENT_MISSING;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.THUMBNAIL_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static io.github.vadimbabich.workspace.support.TestImages.decoded;
import static io.github.vadimbabich.workspace.support.TestImages.imageOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.contract.model.ThumbnailSize;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("A file's thumbnail, read and listed")
class ThumbnailReadIT {

  private static final ThumbnailSize WIDE = new ThumbnailSize(256, 128);

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  @Autowired
  ThumbnailSchedule schedule;

  private long pictures;
  private long photo;
  private String photoTag;
  private long notes;

  @BeforeEach
  void uploadAnImageAndAText() {
    pictures = fixtures.seedAcmeWithFolder("Pictures");

    Item uploadedPhoto = uploaded("photo.jpg", imageOf("jpeg", 1200, 600));
    photo = WireIdentifiers.storedIdOf(uploadedPhoto.getId());
    photoTag = "\"" + uploadedPhoto.getVersion() + "\"";

    Item uploadedNotes = uploaded("notes.txt", "notes".getBytes(StandardCharsets.UTF_8));
    notes = WireIdentifiers.storedIdOf(uploadedNotes.getId());
  }

  @Test
  @DisplayName("the thumbnail is a PNG that fits the box, tagged with the version it shows")
  void theThumbnailIsAPngTaggedWithItsVersion() {
    thumbnailsMade();

    byte[] png = thumbnailOf(photo)
        .expectStatus().isOk()
        .expectHeader().contentType(MediaType.IMAGE_PNG)
        .expectHeader().valueEquals(HttpHeaders.ETAG, photoTag)
        .expectBody(byte[].class).returnResult().getResponseBody();

    BufferedImage thumbnail = decoded(Objects.requireNonNull(png));
    assertThat(thumbnail.getWidth()).isEqualTo(256);
    assertThat(thumbnail.getHeight()).isEqualTo(128);
  }

  @Test
  @DisplayName("the thumbnail runs nothing, is framed nowhere, and is revalidated before the caller's cache shows it")
  void theThumbnailIsServedDefensively() {
    thumbnailsMade();

    thumbnailOf(photo)
        .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
        .expectHeader().valueEquals("Content-Security-Policy", "sandbox; frame-ancestors 'none'")
        .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, no-cache")
        .expectHeader().valueEquals(HttpHeaders.CONTENT_DISPOSITION, "inline");
  }

  @Test
  void aCallerHoldingTheCurrentThumbnailIsToldSo() {
    thumbnailsMade();

    client.mutateWith(alice()).get().uri(thumbnailPath(photo)).header(HttpHeaders.IF_NONE_MATCH, photoTag).exchange()
        .expectStatus().isNotModified()
        .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "private, no-cache")
        .expectBody().isEmpty();
  }

  @Test
  @DisplayName("an image has no thumbnail until the job ran")
  void anImageHasNoThumbnailUntilTheJobRan() {
    expectProblem(thumbnailOf(photo), HttpStatus.NOT_FOUND, THUMBNAIL_NOT_FOUND);
  }

  @Test
  void aFileThatIsNoImageHasNoThumbnail() {
    thumbnailsMade();

    expectProblem(thumbnailOf(notes), HttpStatus.NOT_FOUND, THUMBNAIL_NOT_FOUND);
  }

  @Test
  @DisplayName("once an image's newest version is no image, its thumbnail is gone")
  void aNewVersionThatIsNoImageEndsTheThumbnail() {
    thumbnailsMade();

    client.mutateWith(alice()).put().uri(contentPath(photo)).bodyValue("now a text").exchange()
        .expectStatus().isOk();

    expectProblem(thumbnailOf(photo), HttpStatus.NOT_FOUND, THUMBNAIL_NOT_FOUND);
  }

  @Test
  void aFolderHasNoThumbnail() {
    expectProblem(thumbnailOf(pictures), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  void anotherCompanysFileIsNotFound() {
    thumbnailsMade();
    fixtures.insertGlobex();

    expectProblem(
        client.mutateWith(memberOf("globex", "sub-bob")).get().uri(thumbnailPath(photo)).exchange(),
        HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("a caller who may see the image but not read it gets neither the thumbnail nor its size")
  void aCallerWhoMayNotReadGetsNeitherTheThumbnailNorItsSize() {
    thumbnailsMade();
    fixtures.ownedBy(photo, "seed");
    fixtures.writePolicy(photo, EVERYONE, LEVEL_LIST);

    expectProblem(thumbnailOf(photo), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    assertThat(itemOf(photo).getThumbnail()).isNull();
    assertThat(namesOf(pageAt(client, childrenPath(pictures) + "?hasThumbnail=true", alice()))).isEmpty();
  }

  @Test
  @DisplayName("a trashed image states no thumbnail: none can be read while it is in the trash")
  void aTrashedImageStatesNoThumbnail() {
    thumbnailsMade();

    client.mutateWith(alice()).delete().uri(itemPath(photo)).exchange().expectStatus().isNoContent();

    expectProblem(thumbnailOf(photo), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    assertThat(thumbnailListedFor("photo.jpg", ListingRequests.TRASH)).isNull();
  }

  @Test
  @DisplayName("the tag an upload answered with still renames the image once its thumbnail is made")
  void theTagOfTheUploadStillHoldsOnceTheThumbnailIsMade() {
    String tagOfTheUpload = tagOfAnUploadNamed("fresh.png");
    long fresh = fixtures.idOf(ACME, "fresh.png");

    thumbnailsMade();

    renameUnder(tagOfTheUpload, fresh, "renamed.png").expectStatus().isOk();
  }

  @Test
  @DisplayName("the tag of the image with its thumbnail renames it too, and a tag from before a new version does not")
  void theTagWithTheThumbnailHoldsAndOneBeforeANewVersionDoesNot() {
    String tagOfTheUpload = tagOfAnUploadNamed("fresh.png");
    long fresh = fixtures.idOf(ACME, "fresh.png");

    thumbnailsMade();
    String tagWithTheThumbnail = ListingRequests.currentTagOf(client, fresh, alice());
    assertThat(tagWithTheThumbnail).isNotEqualTo(tagOfTheUpload);

    renameUnder(tagWithTheThumbnail, fresh, "renamed.png").expectStatus().isOk();

    client.mutateWith(alice()).put().uri(contentPath(fresh)).bodyValue(imageOf("png", 300, 600)).exchange()
        .expectStatus().isOk();
    thumbnailsMade();

    renameUnder(tagOfTheUpload, fresh, "again.png").expectStatus().isEqualTo(HttpStatus.PRECONDITION_FAILED);
  }

  private String tagOfAnUploadNamed(String name) {
    return client.mutateWith(alice()).post().uri(filesPath(pictures) + "?name=" + name)
        .bodyValue(imageOf("png", 600, 300)).exchange()
        .expectStatus().isCreated()
        .returnResult(Item.class).getResponseHeaders().getETag();
  }

  private WebTestClient.ResponseSpec renameUnder(String tag, long itemId, String newName) {
    return client.mutateWith(alice()).patch().uri(itemPath(itemId))
        .contentType(ListingRequests.MERGE_PATCH)
        .header(HttpHeaders.IF_MATCH, tag)
        .bodyValue(Map.of("name", newName))
        .exchange();
  }

  @Test
  void theRequestNeedsAToken() {
    client.get().uri(thumbnailPath(photo)).exchange().expectStatus().isUnauthorized();
  }

  @Test
  @DisplayName("a thumbnail whose bytes the store lacks is reported missing")
  void aThumbnailWhoseBytesTheStoreLacksIsMissing() {
    Set<String> keysBefore = storedObjects.keys();
    thumbnailsMade();
    Set<String> keysOfTheThumbnail = new HashSet<>(storedObjects.keys());
    keysOfTheThumbnail.removeAll(keysBefore);

    storedObjects.remove(keysOfTheThumbnail.iterator().next());

    expectProblem(thumbnailOf(photo), HttpStatus.NOT_FOUND, CONTENT_MISSING);
  }

  @Test
  @DisplayName("a listing and the item itself state the thumbnail's size once it is made")
  void aListingAndTheItemStateTheThumbnailsSize() {
    assertThat(itemOf(photo).getThumbnail()).isNull();

    thumbnailsMade();

    assertThat(itemOf(photo).getThumbnail()).isEqualTo(WIDE);
    assertThat(itemOf(notes).getThumbnail()).isNull();
    assertThat(thumbnailListedFor("photo.jpg", childrenPath(pictures))).isEqualTo(WIDE);
    assertThat(thumbnailListedFor("notes.txt", childrenPath(pictures))).isNull();
    assertThat(thumbnailListedFor("photo.jpg", descendantsPath(pictures))).isEqualTo(WIDE);
  }

  @Test
  @DisplayName("an image replaced by a newer one shows the newer one's thumbnail only")
  void aReplacedImageShowsTheNewerThumbnail() {
    thumbnailsMade();

    client.mutateWith(alice()).put().uri(contentPath(photo)).bodyValue(imageOf("png", 300, 600)).exchange()
        .expectStatus().isOk();
    assertThat(itemOf(photo).getThumbnail()).isNull();

    thumbnailsMade();

    assertThat(itemOf(photo).getThumbnail()).isEqualTo(new ThumbnailSize(128, 256));
    assertThat(namesOf(pageAt(client, childrenPath(pictures), alice()))).containsExactly("notes.txt", "photo.jpg");
  }

  @Test
  @DisplayName("the filter lists only files with a thumbnail, each once, page after page and in any order")
  void theFilterListsOnlyFilesWithAThumbnail() {
    uploaded("apple.png", imageOf("png", 600, 300));
    uploaded("pending.gif", imageOf("gif", 600, 300));
    fixtures.run("update rendition set status = 'failed' where version_id = (select max(version_id) from version)");
    thumbnailsMade();

    String withThumbnail = childrenPath(pictures) + "?hasThumbnail=true";

    assertThat(namesOf(pageAt(client, withThumbnail, alice()))).containsExactly("apple.png", "photo.jpg");
    assertThat(namesWalking(client, withThumbnail + "&limit=1", alice())).containsExactly("apple.png", "photo.jpg");
    assertThat(namesOf(pageAt(client, withThumbnail + "&sort=-name", alice())))
        .containsExactly("photo.jpg", "apple.png");
    assertThat(namesOf(pageAt(client, withThumbnail + "&sort=size", alice()))).hasSize(2);
    assertThat(namesOf(pageAt(client, withThumbnail + "&q=aple", alice()))).containsExactly("apple.png");
    assertThat(namesOf(pageAt(client, descendantsPath(pictures) + "?hasThumbnail=true", alice())))
        .containsExactly("apple.png", "photo.jpg");
  }

  @Test
  @DisplayName("a cursor of the filtered listing is refused for the unfiltered one")
  void aCursorOfTheFilteredListingIsRefusedForTheUnfilteredOne() {
    uploaded("apple.png", imageOf("png", 600, 300));
    thumbnailsMade();

    NodePage firstPage = pageAt(client, childrenPath(pictures) + "?hasThumbnail=true&limit=1", alice());

    client.mutateWith(alice()).get().uri(childrenPath(pictures) + "?limit=1&cursor=" + firstPage.getNextCursor())
        .exchange()
        .expectStatus().isBadRequest();
  }

  @Test
  void theFilterTakesNoOtherValueThanTrue() {
    ListingRequests.expectRefusal(client, childrenPath(pictures) + "?hasThumbnail=false", alice(), INVALID_REQUEST);
  }

  private void thumbnailsMade() {
    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();
  }

  private WebTestClient.ResponseSpec thumbnailOf(long fileId) {
    return client.mutateWith(alice()).get().uri(thumbnailPath(fileId)).exchange();
  }

  private Item itemOf(long itemId) {
    return ListingRequests.bodyAt(client, itemPath(itemId), alice(), Item.class);
  }

  private ThumbnailSize thumbnailListedFor(String name, String listingPath) {
    for (Node listedItem : pageAt(client, listingPath, alice()).getItems()) {
      if (listedItem.getName().equals(name)) {
        return listedItem.getThumbnail();
      }
    }

    throw new AssertionError(name + " is not listed at " + listingPath);
  }

  private Item uploaded(String name, byte[] content) {
    Item item = client.mutateWith(alice()).post().uri(filesPath(pictures) + "?name=" + name)
        .bodyValue(content).exchange()
        .expectStatus().isCreated().expectBody(Item.class).returnResult().getResponseBody();

    return Objects.requireNonNull(item);
  }
}

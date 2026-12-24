package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.contentPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.copiesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.filesPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.itemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.trashedItemPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.wireIdOf;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestImages.decoded;
import static io.github.vadimbabich.workspace.support.TestImages.imageOf;
import static io.github.vadimbabich.workspace.support.TestImages.pngDeclaring;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.store.Sha256;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StoredObjects;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.awt.image.BufferedImage;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Thumbnails are made after the upload, by a job")
class ThumbnailJobIT {

  private static final String READY_THUMBNAILS = "rendition where status = 'ready'";
  private static final String FAILED_THUMBNAILS = "rendition where status = 'failed' and attempts = 0";
  private static final ActingParty JOB = new ActingParty(1, "test");

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StoredObjects storedObjects;

  @Autowired
  ThumbnailSchedule schedule;

  @Autowired
  ThumbnailService thumbnails;

  @Autowired
  ContentPurgeSchedule contentPurge;

  private long pictures;
  private Set<String> keysBefore;

  @BeforeEach
  void seedAFolder() {
    pictures = fixtures.seedAcmeWithFolder("Pictures");
    keysBefore = storedObjects.keys();
  }

  @Test
  @DisplayName("an uploaded image has no thumbnail until the job ran, and then one that fits the box")
  void anUploadedImageGetsItsThumbnailWithTheNextRun() {
    uploaded("photo.jpg", imageOf("jpeg", 1200, 600));
    Set<String> keysOfTheUpload = addedKeys();

    assertThat(fixtures.rowsOf("rendition where status = 'pending'")).isOne();

    thumbnailsMade();

    assertThat(fixtures.rowsOf(READY_THUMBNAILS + " and width = 256 and height = 128 and attempts = 1")).isOne();

    Set<String> keysOfTheThumbnail = addedKeys();
    keysOfTheThumbnail.removeAll(keysOfTheUpload);
    assertThat(keysOfTheThumbnail).singleElement().satisfies(this::holdsAPngOf256By128);
  }

  @Test
  @DisplayName("the thumbnail's bytes are recorded with their digest under the image's company")
  void theThumbnailsBytesAreRecorded() {
    uploaded("photo.png", imageOf("png", 600, 600));

    thumbnailsMade();

    String thumbnailKey = fixtures.sql("""
            select blob.storage_key from rendition join blob using (company_id, blob_id)
            where blob.company_id = 1 and blob.stored_etag is not null and blob.storage_key like '1/%'
            """)
        .map(row -> row.get(0, String.class)).one().block();
    String digestOfTheStoredBytes = Sha256.hexOf(storedObjects.bytesAt(Objects.requireNonNull(thumbnailKey)));

    assertThat(fixtures.rowsOf("blob where sha256 = '%s'".formatted(digestOfTheStoredBytes))).isOne();
  }

  @Test
  @DisplayName("a second run makes nothing again")
  void aSecondRunMakesNothingAgain() {
    uploaded("photo.gif", imageOf("gif", 600, 300));
    thumbnailsMade();
    Set<String> keysAfterTheFirstRun = storedObjects.keys();

    thumbnailsMade();

    assertThat(storedObjects.keys()).isEqualTo(keysAfterTheFirstRun);
    assertThat(fixtures.rowsOf("rendition")).isOne();
  }

  @Test
  @DisplayName("an image declaring more pixels than the limit gets no thumbnail, at once and for good")
  void anImageDeclaringTooManyPixelsGetsNoThumbnail() {
    uploaded("flood.png", pngDeclaring(20_000, 20_000));
    Set<String> keysOfTheUpload = addedKeys();

    thumbnailsMade();
    thumbnailsMade();

    assertThat(fixtures.rowsOf("rendition where status = 'failed' and attempts = 1")).isOne();
    assertThat(addedKeys()).isEqualTo(keysOfTheUpload);
  }

  @Test
  @DisplayName("an image whose bytes the store lacks gets none, and the next image still gets its own")
  void anImageWhoseBytesTheStoreLacksGetsNone() {
    uploaded("lost.png", imageOf("png", 600, 300));
    storedObjects.remove(addedKeys().iterator().next());
    uploaded("kept.png", imageOf("png", 600, 300));

    thumbnailsMade();

    assertThat(fixtures.rowsOf(FAILED_THUMBNAILS)).isOne();
    assertThat(fixtures.rowsOf(READY_THUMBNAILS)).isOne();
  }

  @Test
  @DisplayName("an image the store will not hand out waits, uncounted, and the next gets its own")
  void anImageTheStoreWillNotHandOutDoesNotHoldUpTheNext() {
    uploaded("cut.png", imageOf("png", 600, 300));
    storedObjects.put(addedKeys().iterator().next(), new byte[0]);
    uploaded("kept.png", imageOf("png", 600, 300));

    thumbnailsMade();

    assertThat(fixtures.rowsOf("rendition where status = 'pending' and attempts = 0")).isOne();
    assertThat(fixtures.rowsOf(READY_THUMBNAILS)).isOne();
  }

  @Test
  @DisplayName("images the store will not hand out go behind the others, so a later image gets its thumbnail")
  void imagesTheStoreWillNotHandOutGoBehindTheOthers() {
    uploaded("cut.png", imageOf("png", 600, 300));
    uploaded("cut-too.png", imageOf("png", 300, 600));

    for (String keyOfACutImage : addedKeys()) {
      storedObjects.put(keyOfACutImage, new byte[0]);
    }

    uploaded("kept.png", imageOf("png", 600, 300));

    thumbnailsMade();
    assertThat(fixtures.rowsOf(READY_THUMBNAILS)).as("the turn ends at the two cut images").isZero();

    thumbnailsMade();
    assertThat(fixtures.rowsOf(READY_THUMBNAILS)).isOne();
    assertThat(fixtures.rowsOf("rendition where status = 'pending' and attempts = 0")).isEqualTo(2);
  }

  @Test
  @DisplayName("a copy and a new version each get a thumbnail of their own")
  void aCopyAndANewVersionEachGetTheirOwn() {
    long photo = uploaded("photo.png", imageOf("png", 600, 300));

    copied(photo, "copy.png");
    client.mutateWith(alice()).put().uri(contentPath(photo)).bodyValue(imageOf("png", 300, 600)).exchange()
        .expectStatus().isOk();

    thumbnailsMade();

    assertThat(fixtures.rowsOf(READY_THUMBNAILS)).isEqualTo(3);
    assertThat(fixtures.rowsOf("current_rendition where width = 128 and height = 256 and node_id = " + photo)).isOne();
  }

  @Test
  @DisplayName("the thumbnails of every company are made")
  void theThumbnailsOfEveryCompanyAreMade() {
    uploaded("photo.png", imageOf("png", 600, 300));
    fixtures.insertGlobex();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select 2, node_id, 0, 'Plans', 'seed', 'seed' from node where company_id = 2
        """);
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select 2, node_id, 1, 'lost.png', 'seed', 'seed' from node where company_id = 2 and name = 'Plans'
        """);
    fixtures.run("""
        with stored as (insert into blob (company_id, storage_key) values (2, '2/nothing-there') returning blob_id)
        insert into version (company_id, node_id, blob_id, size_bytes, content_type, author)
        select 2, node.node_id, stored.blob_id, 10, 'image/png', 'seed'
        from stored, node where node.company_id = 2 and node.name = 'lost.png'
        """);

    thumbnailsMade();

    assertThat(fixtures.rowsOf(READY_THUMBNAILS + " and company_id = 1")).isOne();
    assertThat(fixtures.rowsOf(FAILED_THUMBNAILS + " and company_id = 2")).isOne();
  }

  @Test
  @DisplayName("the bytes of a purged image's thumbnail go with the image's own")
  void theBytesOfAPurgedImagesThumbnailGo() {
    long photo = uploaded("photo.png", imageOf("png", 600, 300));
    thumbnailsMade();
    assertThat(addedKeys()).hasSize(2);

    client.mutateWith(alice()).delete().uri(itemPath(photo)).exchange().expectStatus().isNoContent();
    client.mutateWith(alice()).delete().uri(trashedItemPath(photo)).exchange().expectStatus().isNoContent();
    StepVerifier.create(contentPurge.deleteUnusedBytes()).verifyComplete();

    assertThat(addedKeys()).isEmpty();
    assertThat(fixtures.rowsOf("blob")).isZero();
    assertThat(fixtures.rowsOf("rendition")).isZero();
  }

  @Test
  @DisplayName("a thumbnail whose rendition no longer waits is not recorded, and neither are its bytes")
  void aThumbnailWhoseRenditionNoLongerWaitsIsNotRecorded() {
    uploaded("photo.png", imageOf("png", 600, 300));
    PendingThumbnail pending = firstPending();
    StoredThumbnail late = new StoredThumbnail("1/late", "\"tag\"", "0".repeat(64), 256, 128);

    fixtures.run("update rendition set status = 'failed'");

    StepVerifier.create(thumbnails.record(pending, late).contextWrite(JOB::actingIn))
        .verifyError(RenditionNotPendingException.class);
    assertThat(fixtures.rowsOf("blob where storage_key = '1/late'")).isZero();
  }

  @Test
  @DisplayName("an image whose drawing was begun three times and never ended is given up, and not drawn again")
  void anImageBegunThreeTimesIsGivenUp() {
    uploaded("photo.png", imageOf("png", 600, 300));
    Set<String> keysOfTheUpload = addedKeys();

    for (int begun = 0; begun < 3; begun++) {
      StepVerifier.create(thumbnails.countAttempt(firstPending()).contextWrite(JOB::actingIn)).verifyComplete();
    }

    assertThat(fixtures.rowsOf("rendition where status = 'pending' and attempts = 3")).isOne();

    thumbnailsMade();

    assertThat(fixtures.rowsOf("rendition where status = 'failed' and attempts = 3")).isOne();
    assertThat(addedKeys()).isEqualTo(keysOfTheUpload);
  }

  @Test
  @DisplayName("an attempt given back leaves the image as it was before the attempt")
  void anAttemptGivenBackLeavesTheImageAsItWas() {
    uploaded("photo.png", imageOf("png", 600, 300));
    PendingThumbnail beforeTheAttempt = firstPending();

    StepVerifier.create(thumbnails.countAttempt(beforeTheAttempt).contextWrite(JOB::actingIn)).verifyComplete();
    assertThat(fixtures.rowsOf("rendition where status = 'pending' and attempts = 1")).isOne();

    StepVerifier.create(thumbnails.giveBackTheAttempt(beforeTheAttempt).contextWrite(JOB::actingIn)).verifyComplete();
    assertThat(fixtures.rowsOf("rendition where status = 'pending' and attempts = 0")).isOne();
  }

  private PendingThumbnail firstPending() {
    List<PendingThumbnail> pending = thumbnails.pendingIn(1).contextWrite(JOB::actingIn).block();

    return Objects.requireNonNull(pending).getFirst();
  }

  private void thumbnailsMade() {
    StepVerifier.create(schedule.makeThumbnails()).verifyComplete();
  }

  private void holdsAPngOf256By128(String storageKey) {
    BufferedImage thumbnail = decoded(storedObjects.bytesAt(storageKey));

    assertThat(thumbnail.getWidth()).isEqualTo(256);
    assertThat(thumbnail.getHeight()).isEqualTo(128);
  }

  private Set<String> addedKeys() {
    Set<String> addedKeys = new HashSet<>(storedObjects.keys());
    addedKeys.removeAll(keysBefore);

    return addedKeys;
  }

  private long uploaded(String name, byte[] image) {
    WebTestClient.ResponseSpec uploadResponse = client.mutateWith(alice()).post()
        .uri(filesPath(pictures) + "?name=" + name)
        .bodyValue(image)
        .exchange();

    return idIn(uploadResponse);
  }

  private void copied(long source, String name) {
    WebTestClient.ResponseSpec copyResponse = client.mutateWith(alice()).post()
        .uri(copiesPath(source))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("parentId", wireIdOf(pictures), "name", name))
        .exchange();

    idIn(copyResponse);
  }

  private static long idIn(WebTestClient.ResponseSpec response) {
    Item item = response.expectStatus().isCreated().expectBody(Item.class).returnResult().getResponseBody();

    return WireIdentifiers.storedIdOf(Objects.requireNonNull(item).getId());
  }
}

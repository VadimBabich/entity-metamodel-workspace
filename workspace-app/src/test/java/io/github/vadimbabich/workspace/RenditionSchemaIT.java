package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.SqlStates.CHECK_VIOLATION;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.SqlStates;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The renditions of a version")
class RenditionSchemaIT {

  private static final String PENDING_THUMBNAIL =
      "rendition where kind = 'thumbnail' and status = 'pending' and attempts = 0 and blob_id is null";

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long file;

  @BeforeEach
  void seedAFile() {
    long folder = fixtures.seedAcmeWithFolder("Pictures");

    fixtures.insertChildren(folder, "kind_rank, name", "(1, 'photo')");
    file = fixtures.idOf(ACME, "photo");
  }

  @ParameterizedTest
  @ValueSource(strings = {"image/png", "image/jpeg", "image/gif"})
  void aVersionOfAnImageTheJdkReadsAsksForAThumbnail(String contentType) {
    long version = versionOf("1/source", contentType);

    assertThat(fixtures.rowsOf(PENDING_THUMBNAIL + " and version_id = " + version)).isOne();
  }

  @ParameterizedTest
  @ValueSource(strings = {"image/svg+xml", "image/webp", "text/plain", "application/pdf"})
  void aVersionOfAnythingElseAsksForNone(String contentType) {
    versionOf("1/source", contentType);

    assertThat(fixtures.rowsOf("rendition")).isZero();
  }

  @Test
  void aVersionOfNoDetectedTypeAsksForNone() {
    fixtures.writeVersion(file, "1/source", 10, "2026-12-01T10:00:00Z");

    assertThat(fixtures.rowsOf("rendition")).isZero();
  }

  @Test
  @DisplayName("a purge removes a file's renditions with its versions, and their bytes become unused")
  void aPurgeRemovesTheRenditionsWithTheVersions() {
    madeReady(versionOf("1/source", "image/png"), "1/thumbnail");
    versionOf("1/newer-source", "image/png");
    assertThat(fixtures.rowsOf("unused_blob")).isZero();

    fixtures.trash(file);
    fixtures.run("delete from purgeable_item where node_id = " + file);

    assertThat(fixtures.rowsOf("rendition")).isZero();
    assertThat(fixtures.rowsOf("version")).isZero();
    assertThat(fixtures.rowsOf("unused_blob where storage_key = '1/thumbnail'")).isOne();
    assertThat(fixtures.rowsOf("unused_blob")).isEqualTo(3);
    assertThat(fixtures.rowsOf("company_with_unused_blob")).isOne();
  }

  @Test
  void aVersionIsNotDeletedFromUnderItsRendition() {
    long version = versionOf("1/source", "image/png");

    assertThatThrownBy(() -> fixtures.run("delete from version where version_id = " + version))
        .satisfies(SqlStates.refusedWith(SqlStates.RESTRICT_VIOLATION));
  }

  @Test
  @DisplayName("bytes a rendition uses are not unused, whatever their row says")
  void bytesARenditionUsesAreNotUnused() {
    madeReady(versionOf("1/source", "image/png"), "1/thumbnail");

    fixtures.run("update blob set released_at = now() where storage_key = '1/thumbnail'");

    assertThat(fixtures.rowsOf("unused_blob")).isZero();
    assertThat(fixtures.rowsOf("company_with_unused_blob")).isZero();
  }

  @Test
  void bytesARenditionUsesCannotBeDeleted() {
    madeReady(versionOf("1/source", "image/png"), "1/thumbnail");

    assertThatThrownBy(() -> fixtures.run("delete from blob where storage_key = '1/thumbnail'"))
        .satisfies(SqlStates.refusedWith(SqlStates.RESTRICT_VIOLATION));
  }

  @Test
  void aReadyRenditionNamesItsBytes() {
    long version = versionOf("1/source", "image/png");

    assertThatThrownBy(() -> fixtures.run("update rendition set status = 'ready' where version_id = " + version))
        .satisfies(SqlStates.refusedWith(CHECK_VIOLATION));
  }

  @Test
  void aRenditionThatIsNotReadyNamesNoBytes() {
    long version = versionOf("1/source", "image/png");

    madeReady(version, "1/thumbnail");

    assertThatThrownBy(() -> fixtures.run("update rendition set status = 'failed' where version_id = " + version))
        .satisfies(SqlStates.refusedWith(CHECK_VIOLATION));
  }

  @Test
  @DisplayName("only the rendition of a file's newest version is its current one")
  void onlyTheNewestVersionsRenditionIsCurrent() {
    long older = versionOf("1/older", "image/png");
    long newer = versionOf("1/newer", "image/png");

    madeReady(older, "1/older-thumbnail");

    assertThat(fixtures.rowsOf("current_rendition where node_id = " + file)).isOne();
    assertThat(fixtures.rowsOf("current_rendition where status = 'pending' and version_id = " + newer)).isOne();
  }

  @Test
  @DisplayName("a file whose newest version is no image has no current rendition")
  void aFileWhoseNewestVersionIsNoImageHasNoCurrentRendition() {
    madeReady(versionOf("1/picture", "image/png"), "1/thumbnail");
    versionOf("1/text", "text/plain");

    assertThat(fixtures.rowsOf("current_rendition")).isZero();
  }

  @Test
  void aCompanySeesOnlyItsOwnRenditions() {
    versionOf("1/source", "image/png");
    fixtures.insertGlobex();

    StepVerifier.create(renditionsSeenBy(1)).expectNext(1L).verifyComplete();
    StepVerifier.create(renditionsSeenBy(2)).expectNext(0L).verifyComplete();
  }

  @Test
  @DisplayName("the companies with thumbnails to make are known before a transaction names a company")
  void theCompaniesWithPendingRenditionsAreKnownToAnyParty() {
    long version = versionOf("1/source", "image/png");

    StepVerifier.create(companiesWithPendingRenditionsSeenBy(2)).expectNext(1L).verifyComplete();

    madeReady(version, "1/thumbnail");

    StepVerifier.create(companiesWithPendingRenditionsSeenBy(2)).expectNext(0L).verifyComplete();
  }

  private Flux<Long> renditionsSeenBy(long companyId) {
    return counted("select count(*) from rendition", companyId);
  }

  private Flux<Long> companiesWithPendingRenditionsSeenBy(long companyId) {
    return counted("select count(*) from company_with_pending_rendition", companyId);
  }

  private Flux<Long> counted(String query, long companyId) {
    Map<String, String> settings = CallerDatabase.settingsOf("system:test", companyId, "{}", "0");

    return callers.readWithSettings(settings, query, row -> row.get(0, Long.class));
  }

  private long versionOf(String storageKey, String contentType) {
    fixtures.run("""
        with stored as (insert into blob (company_id, storage_key) values (1, '%s') returning blob_id)
        insert into version (company_id, node_id, blob_id, size_bytes, content_type, author)
        select 1, %d, blob_id, 10, '%s', 'seed' from stored
        """.formatted(storageKey, file, contentType));

    return fixtures.longSelectedBy("select max(version_id) from version", Map.of());
  }

  private void madeReady(long version, String storageKey) {
    fixtures.run("""
        with stored as (insert into blob (company_id, storage_key) values (1, '%s') returning blob_id)
        update rendition
        set status = 'ready', blob_id = stored.blob_id, width = 256, height = 128
        from stored
        where rendition.version_id = %d
        """.formatted(storageKey, version));
  }
}

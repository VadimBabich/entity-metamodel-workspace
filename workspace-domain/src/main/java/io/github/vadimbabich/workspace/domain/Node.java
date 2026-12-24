package io.github.vadimbabich.workspace.domain;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * A folder or a file, in one table so that a folder's listing (folders first, then files) is one index-ordered query.
 */
@Table("node")
public record Node(
    @Id @Column("node_id") @Nullable Long id,
    @Column("company_id") Long companyId,
    @Column("parent_id") @Nullable Long parentId,
    @Column("kind_rank") Short kindRank,
    @Column("name") String name,
    @Column("size_bytes") Long sizeBytes,
    @Column("media_kind") Short mediaKind,
    @Column("content_type") @Nullable String contentType,
    @Column("user_metadata") UserMetadata userMetadata,
    @Column("created_by") @Nullable String createdBy,
    @Column("owner") @Nullable String owner,
    @Column("created_at") @Nullable Instant createdAt,
    @Column("modified_by") @Nullable String modifiedBy,
    @Column("modified_at") @Nullable Instant modifiedAt,
    @Column("deleted_at") @Nullable Instant deletedAt,
    @ReadOnlyProperty @Column("revision") @Nullable Long revision,
    @ReadOnlyProperty @Column("name_key") @Nullable String nameKey,
    @ReadOnlyProperty @Column("kind_rank_reversed") @Nullable Short kindRankReversed,
    @ReadOnlyProperty @Column("size_bytes_reversed") @Nullable Long sizeBytesReversed,
    @ReadOnlyProperty @Column("modified_at_reversed") @Nullable Long modifiedAtReversed,
    @ReadOnlyProperty @Column("media_kind_reversed") @Nullable Short mediaKindReversed) {

  public static final short FOLDER = 0;
  public static final short FILE = 1;

  private static final short NO_MEDIA_KIND = 0;
  private static final long NO_SIZE = 0;

  public static Node newFolder(long companyId, long parentId, String name, String creator) {
    UserMetadata noMetadata = new UserMetadata(Map.of());

    return unsaved(companyId, parentId, FOLDER, name, NO_SIZE, NO_MEDIA_KIND, null, noMetadata, creator);
  }

  public static Node newFile(
      long companyId, long parentId, String name, long sizeBytes, short mediaKind, String contentType,
      String creator) {
    UserMetadata noMetadata = new UserMetadata(Map.of());

    return unsaved(companyId, parentId, FILE, name, sizeBytes, mediaKind, contentType, noMetadata, creator);
  }

  /** The copier becomes creator and owner; the source's times and last modifier are not taken over. */
  public static Node newCopyOf(Node sourceFile, long folderId, String name, String copier) {
    return unsaved(
        sourceFile.companyId(), folderId, FILE, name, sourceFile.sizeBytes(), sourceFile.mediaKind(),
        sourceFile.contentType(), sourceFile.userMetadata(), copier);
  }

  public boolean isFolder() {
    return kindRank == FOLDER;
  }

  private static Node unsaved(
      long companyId, long parentId, short kindRank, String name, long sizeBytes, short mediaKind,
      @Nullable String contentType, UserMetadata userMetadata, String creator) {
    return new Node(
        null, companyId, parentId, kindRank, name, sizeBytes, mediaKind, contentType, userMetadata, creator, creator,
        null, null, null, null, null, null, null, null, null, null);
  }
}

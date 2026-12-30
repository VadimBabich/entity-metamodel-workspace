package io.github.vadimbabich.workspace.support;

public final class ProblemTypes {

  public static final String BASE = "https://vadimbabich.github.io/entity-metamodel-workspace/problems/";
  public static final String ITEM_NOT_FOUND = BASE + "item-not-found";
  public static final String PERMISSION_DENIED = BASE + "permission-denied";
  public static final String QUOTA_EXCEEDED = BASE + "quota-exceeded";
  public static final String INVALID_REQUEST = BASE + "invalid-request";
  public static final String INVALID_NAME = BASE + "invalid-name";
  public static final String FOLDER_TOO_DEEP = BASE + "folder-too-deep";
  public static final String TAG_NAME_TOO_LONG = BASE + "tag-name-too-long";
  public static final String TOO_MANY_TAGS_ON_ITEM = BASE + "too-many-tags-on-item";
  public static final String TOO_MANY_TAGS_IN_COMPANY = BASE + "too-many-tags-in-company";
  public static final String TAGS_BUSY = BASE + "tags-busy";
  public static final String FILE_AT_TOP_LEVEL = BASE + "file-at-top-level";
  public static final String COPY_OF_A_FOLDER = BASE + "copy-of-a-folder";
  public static final String NEW_OWNER_UNSUITABLE = BASE + "new-owner-unsuitable";
  public static final String FOLDER_INTO_ITSELF = BASE + "folder-into-itself";
  public static final String NAME_TAKEN = BASE + "name-taken";
  public static final String PRECONDITION_FAILED = BASE + "precondition-failed";
  public static final String FOLDER_NOT_EMPTY = BASE + "folder-not-empty";
  public static final String ANCESTOR_TRASHED = BASE + "ancestor-trashed";
  public static final String OPERATION_NOT_FOUND = BASE + "operation-not-found";
  public static final String CONTENT_MISSING = BASE + "content-missing";
  public static final String THUMBNAIL_NOT_FOUND = BASE + "thumbnail-not-found";
  public static final String EMPTY_CONTENT = BASE + "empty-content";
  public static final String DIGEST_MISMATCH = BASE + "digest-mismatch";
  public static final String FILE_TOO_LARGE = BASE + "file-too-large";
  public static final String UPLOAD_STALLED = BASE + "upload-stalled";
  public static final String RANGE_NOT_SATISFIABLE = BASE + "range-not-satisfiable";
  public static final String CONTENT_STORE_UNAVAILABLE = BASE + "content-store-unavailable";
  public static final String INVALID_CURSOR = BASE + "invalid-cursor";
  public static final String CURSOR_OF_ANOTHER_QUERY = BASE + "cursor-of-another-query";
  public static final String UNSUPPORTED_SORT = BASE + "unsupported-sort";
  public static final String TOO_MANY_SUBTREE_READS = BASE + "too-many-subtree-reads";
  public static final String SUBTREE_READS_AT_CAPACITY = BASE + "subtree-reads-at-capacity";
  public static final String TOO_MANY_SHARED_ITEM_READS = BASE + "too-many-shared-item-reads";
  public static final String SHARED_ITEM_READS_AT_CAPACITY = BASE + "shared-item-reads-at-capacity";

  private ProblemTypes() {
  }
}

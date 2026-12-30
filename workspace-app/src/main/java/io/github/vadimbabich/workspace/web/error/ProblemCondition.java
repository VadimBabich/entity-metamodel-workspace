package io.github.vadimbabich.workspace.web.error;

import java.net.URI;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * The problems the API answers with (RFC 9457). A code is part of the type URI clients match on, so renaming one
 * breaks the API.
 */
public enum ProblemCondition {

  INVALID_REQUEST("invalid-request", HttpStatus.BAD_REQUEST),
  INVALID_CURSOR("invalid-cursor", HttpStatus.BAD_REQUEST),
  CURSOR_OF_ANOTHER_QUERY("cursor-of-another-query", HttpStatus.BAD_REQUEST),
  UNSUPPORTED_SORT("unsupported-sort", HttpStatus.BAD_REQUEST),
  INVALID_NAME("invalid-name", HttpStatus.BAD_REQUEST),
  EMPTY_CONTENT("empty-content", HttpStatus.BAD_REQUEST),
  DIGEST_MISMATCH("digest-mismatch", HttpStatus.BAD_REQUEST),
  UNAUTHENTICATED("unauthenticated", HttpStatus.UNAUTHORIZED),
  PERMISSION_DENIED("permission-denied", HttpStatus.FORBIDDEN),
  QUOTA_EXCEEDED("quota-exceeded", HttpStatus.FORBIDDEN),
  ITEM_NOT_FOUND("item-not-found", HttpStatus.NOT_FOUND),
  CONTENT_MISSING("content-missing", HttpStatus.NOT_FOUND),
  THUMBNAIL_NOT_FOUND("thumbnail-not-found", HttpStatus.NOT_FOUND),
  OPERATION_NOT_FOUND("operation-not-found", HttpStatus.NOT_FOUND),
  UPLOAD_STALLED("upload-stalled", HttpStatus.REQUEST_TIMEOUT),
  NAME_TAKEN("name-taken", HttpStatus.CONFLICT),
  FOLDER_INTO_ITSELF("folder-into-itself", HttpStatus.CONFLICT),
  FOLDER_NOT_EMPTY("folder-not-empty", HttpStatus.CONFLICT),
  ANCESTOR_TRASHED("ancestor-trashed", HttpStatus.CONFLICT),
  PRECONDITION_FAILED("precondition-failed", HttpStatus.PRECONDITION_FAILED),
  FILE_TOO_LARGE("file-too-large", HttpStatus.CONTENT_TOO_LARGE),
  RANGE_NOT_SATISFIABLE("range-not-satisfiable", HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE),
  FOLDER_TOO_DEEP("folder-too-deep", HttpStatus.UNPROCESSABLE_CONTENT),
  FILE_AT_TOP_LEVEL("file-at-top-level", HttpStatus.UNPROCESSABLE_CONTENT),
  COPY_OF_A_FOLDER("copy-of-a-folder", HttpStatus.UNPROCESSABLE_CONTENT),
  NEW_OWNER_UNSUITABLE("new-owner-unsuitable", HttpStatus.UNPROCESSABLE_CONTENT),
  TAG_NAME_TOO_LONG("tag-name-too-long", HttpStatus.UNPROCESSABLE_CONTENT),
  TOO_MANY_TAGS_ON_ITEM("too-many-tags-on-item", HttpStatus.UNPROCESSABLE_CONTENT),
  TOO_MANY_TAGS_IN_COMPANY("too-many-tags-in-company", HttpStatus.UNPROCESSABLE_CONTENT),
  TOO_MANY_SUBTREE_READS("too-many-subtree-reads", HttpStatus.TOO_MANY_REQUESTS),
  SUBTREE_READS_AT_CAPACITY("subtree-reads-at-capacity", HttpStatus.SERVICE_UNAVAILABLE),
  TOO_MANY_SHARED_ITEM_READS("too-many-shared-item-reads", HttpStatus.TOO_MANY_REQUESTS),
  SHARED_ITEM_READS_AT_CAPACITY("shared-item-reads-at-capacity", HttpStatus.SERVICE_UNAVAILABLE),
  TAGS_BUSY("tags-busy", HttpStatus.SERVICE_UNAVAILABLE),
  CONTENT_STORE_UNAVAILABLE("content-store-unavailable", HttpStatus.SERVICE_UNAVAILABLE),
  IDENTITY_PROVIDER_UNAVAILABLE("identity-provider-unavailable", HttpStatus.SERVICE_UNAVAILABLE);

  private static final String TYPE_BASE = "https://vadimbabich.github.io/entity-metamodel-workspace/problems/";

  private final String code;
  private final HttpStatus status;
  private final URI type;

  ProblemCondition(String code, HttpStatus status) {
    this.code = code;
    this.status = status;
    this.type = typeOfCode(code);
  }

  private static Optional<ProblemCondition> identifiedBy(URI problemType) {
    for (ProblemCondition condition : values()) {
      if (condition.type.equals(problemType)) {
        return Optional.of(condition);
      }
    }

    return Optional.empty();
  }

  /** Empty for a problem that is none of these, such as one the framework makes from a status alone. */
  public static Optional<ProblemCondition> namedBy(ProblemDetail problem) {
    URI problemType = problem.getType();

    if (problemType == null) {
      return Optional.empty();
    }

    return identifiedBy(problemType);
  }

  public static URI typeOfCode(String code) {
    return URI.create(TYPE_BASE + code);
  }

  public String code() {
    return code;
  }

  boolean shedsLoad() {
    return this == SUBTREE_READS_AT_CAPACITY || this == SHARED_ITEM_READS_AT_CAPACITY || this == TAGS_BUSY;
  }

  boolean omitsStackTrace() {
    return shedsLoad() || this == IDENTITY_PROVIDER_UNAVAILABLE;
  }

  HttpStatus status() {
    return status;
  }

  URI type() {
    return type;
  }
}

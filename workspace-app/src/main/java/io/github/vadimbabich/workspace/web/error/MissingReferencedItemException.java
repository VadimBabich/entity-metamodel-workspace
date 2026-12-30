package io.github.vadimbabich.workspace.web.error;

import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The caller sees no item with the id a request's body names. The id is kept for the audit trail alone: were it a
 * property of the problem, the answer would carry it.
 */
public final class MissingReferencedItemException extends ProblemConditionException {

  private final @Nullable Long referencedItemId;

  private MissingReferencedItemException(String pointer, @Nullable Long referencedItemId) {
    super(ProblemCondition.ITEM_NOT_FOUND);
    this.referencedItemId = referencedItemId;
    getBody().setProperty(ERRORS, List.of(InvalidInput.missingItemAt(pointer)));
  }

  public static MissingReferencedItemException at(String pointer, long referencedItemId) {
    return new MissingReferencedItemException(pointer, referencedItemId);
  }

  /** For an id that names no stored key. */
  public static MissingReferencedItemException malformedAt(String pointer) {
    return new MissingReferencedItemException(pointer, null);
  }

  Optional<Long> referencedItemId() {
    return Optional.ofNullable(referencedItemId);
  }
}

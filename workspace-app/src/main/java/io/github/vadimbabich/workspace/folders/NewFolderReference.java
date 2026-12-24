package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.InvalidInput;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import reactor.core.publisher.Mono;

// A patch names two items, so the refusal says which one is missing.
final class NewFolderReference {

  private static final String MEMBER = "/parentId";

  private NewFolderReference() {
  }

  static <T> Mono<T> refused() {
    return Mono.error(NewFolderReference::missing);
  }

  static ProblemConditionException missing() {
    return ProblemConditionException.invalidAt(ProblemCondition.ITEM_NOT_FOUND, InvalidInput.missingItemAt(MEMBER));
  }
}

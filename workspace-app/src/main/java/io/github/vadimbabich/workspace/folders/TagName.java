package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;

// The whole company sees a tag's name, so it follows the rules of an item's name.
record TagName(String text) {

  static TagName typed(String typedName, int longestName) {
    String trimmedName = withoutWhiteSpaceAtEitherEnd(typedName);
    ItemName ruledName = new ItemName(trimmedName);

    int characters = trimmedName.codePointCount(0, trimmedName.length());
    if (characters > longestName) {
      throw new ProblemConditionException(ProblemCondition.TAG_NAME_TOO_LONG);
    }

    return new TagName(ruledName.text());
  }

  // String.strip leaves the no-break spaces, which an item's name refuses at either end.
  private static String withoutWhiteSpaceAtEitherEnd(String typedName) {
    int start = 0;
    int end = typedName.length();

    while (start < end && isWhiteSpace(typedName.codePointAt(start))) {
      start += Character.charCount(typedName.codePointAt(start));
    }

    while (end > start && isWhiteSpace(typedName.codePointBefore(end))) {
      end -= Character.charCount(typedName.codePointBefore(end));
    }

    return typedName.substring(start, end);
  }

  private static boolean isWhiteSpace(int character) {
    return Character.isWhitespace(character) || Character.isSpaceChar(character);
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.Set;

// The rules the contract's schema cannot state. A name is stored as sent, so a name outside them is refused, never
// trimmed. The invisible characters are listed by hand because Unicode's own list is not stable; which characters
// are assigned at all is left to the database, whose tables fold the name.
record ItemName(String text) {

  private static final String PATH_SEPARATOR = "/";
  private static final Set<String> PATH_REFERENCES = Set.of(".", "..");

  private static final Set<Integer> CATEGORIES_NO_NAME_HOLDS = Set.of(
      (int) Character.SURROGATE,
      (int) Character.LINE_SEPARATOR,
      (int) Character.PARAGRAPH_SEPARATOR);

  private static final int FIRST_EMBEDDING_OR_OVERRIDE = 0x202A;
  private static final int LAST_EMBEDDING_OR_OVERRIDE = 0x202E;
  private static final int FIRST_ISOLATE = 0x2066;
  private static final int LAST_ISOLATE = 0x2069;

  private static final int ZERO_WIDTH_SPACE = 0x200B;
  private static final int BYTE_ORDER_MARK = 0xFEFF;
  private static final int SOFT_HYPHEN = 0x00AD;
  private static final int HANGUL_CHOSEONG_FILLER = 0x115F;
  private static final int HANGUL_JUNGSEONG_FILLER = 0x1160;
  private static final int HANGUL_FILLER = 0x3164;
  private static final int HALFWIDTH_HANGUL_FILLER = 0xFFA0;
  private static final Set<Integer> INVISIBLE_WITHOUT_A_USE_IN_A_NAME = Set.of(
      ZERO_WIDTH_SPACE, BYTE_ORDER_MARK, SOFT_HYPHEN,
      HANGUL_CHOSEONG_FILLER, HANGUL_JUNGSEONG_FILLER, HANGUL_FILLER, HALFWIDTH_HANGUL_FILLER);

  private static final int FIRST_TAG_CHARACTER = 0xE0000;
  private static final int LAST_TAG_CHARACTER = 0xE007F;

  private static final int BRAILLE_PATTERN_BLANK = 0x2800;
  private static final int FIRST_VARIATION_SELECTOR = 0xFE00;
  private static final int LAST_VARIATION_SELECTOR = 0xFE0F;
  private static final int FIRST_SUPPLEMENTARY_VARIATION_SELECTOR = 0xE0100;
  private static final int LAST_SUPPLEMENTARY_VARIATION_SELECTOR = 0xE01EF;

  ItemName {
    if (breaksARule(text)) {
      throw new ProblemConditionException(ProblemCondition.INVALID_NAME);
    }
  }

  private static boolean breaksARule(String name) {
    if (name.isEmpty()) {
      return true;
    }

    if (PATH_REFERENCES.contains(name)) {
      return true;
    }

    if (name.contains(PATH_SEPARATOR)) {
      return true;
    }

    if (name.codePoints().anyMatch(ItemName::isRefusedAnywhere)) {
      return true;
    }

    if (name.codePoints().allMatch(ItemName::showsNothing)) {
      return true;
    }

    return startsOrEndsWithWhiteSpace(name);
  }

  private static boolean isRefusedAnywhere(int character) {
    if (Character.isISOControl(character)) {
      return true;
    }

    if (CATEGORIES_NO_NAME_HOLDS.contains(Character.getType(character))) {
      return true;
    }

    if (turnsTheDirectionOfTheTextAfterIt(character)) {
      return true;
    }

    if (INVISIBLE_WITHOUT_A_USE_IN_A_NAME.contains(character)) {
      return true;
    }

    return isBetween(character, FIRST_TAG_CHARACTER, LAST_TAG_CHARACTER);
  }

  private static boolean turnsTheDirectionOfTheTextAfterIt(int character) {
    if (isBetween(character, FIRST_EMBEDDING_OR_OVERRIDE, LAST_EMBEDDING_OR_OVERRIDE)) {
      return true;
    }

    return isBetween(character, FIRST_ISOLATE, LAST_ISOLATE);
  }

  private static boolean showsNothing(int character) {
    if (Character.getType(character) == Character.FORMAT) {
      return true;
    }

    if (character == BRAILLE_PATTERN_BLANK) {
      return true;
    }

    if (isBetween(character, FIRST_VARIATION_SELECTOR, LAST_VARIATION_SELECTOR)) {
      return true;
    }

    return isBetween(character, FIRST_SUPPLEMENTARY_VARIATION_SELECTOR, LAST_SUPPLEMENTARY_VARIATION_SELECTOR);
  }

  private static boolean startsOrEndsWithWhiteSpace(String name) {
    int firstCharacter = name.codePointAt(0);
    int lastCharacter = name.codePointBefore(name.length());

    return isWhiteSpace(firstCharacter) || isWhiteSpace(lastCharacter);
  }

  private static boolean isWhiteSpace(int character) {
    return Character.isWhitespace(character) || Character.isSpaceChar(character);
  }

  private static boolean isBetween(int character, int first, int last) {
    return character >= first && character <= last;
  }
}

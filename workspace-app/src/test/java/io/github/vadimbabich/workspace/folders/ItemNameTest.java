package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("An item's name")
class ItemNameTest {

  @ParameterizedTest
  @ValueSource(strings = {"report.pdf", "...", ".hidden", "a.b.", "two words", "back\\slash", "naïve 文件", "📁"})
  void aNameWithinTheRulesIsKeptAsGiven(String acceptedName) {
    assertThat(new ItemName(acceptedName).text()).isEqualTo(acceptedName);
  }

  @ParameterizedTest
  @ValueSource(strings = {".", ".."})
  void aNameThatRefersToAFolderInAPathIsRefused(String pathReference) {
    assertRefused(pathReference);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/", "a/b", "/leading", "trailing/"})
  void aNameHoldingASlashIsRefused(String nameWithASlash) {
    assertRefused(nameWithASlash);
  }

  @ParameterizedTest
  @ValueSource(strings = {"nul\u0000", "tab\there", "line\nbreak", "delete\u007f", "next\u0085line", "\u009fend"})
  void aNameHoldingAControlCharacterIsRefused(String nameWithAControlCharacter) {
    assertRefused(nameWithAControlCharacter);
  }

  @ParameterizedTest
  @ValueSource(strings = {" leading", "trailing ", " ", "\u00a0no-break", "ideographic\u3000", "ends\u2028"})
  void aNameStartingOrEndingWithWhiteSpaceIsRefused(String nameWithWhiteSpaceAtAnEnd) {
    assertRefused(nameWithWhiteSpaceAtAnEnd);
  }

  @ParameterizedTest
  @ValueSource(strings = {"line\u2028separator", "paragraph\u2029separator"})
  void aNameHoldingALineBreakThatIsNoControlCharacterIsRefused(String nameWithALineBreak) {
    assertRefused(nameWithALineBreak);
  }

  @ParameterizedTest
  @ValueSource(strings = {"high\ud800alone", "low\udc00alone", "ends-high\ud83d", "\udcc1starts-low"})
  @DisplayName("half a surrogate pair is no character: the database would store another one in its place")
  void aNameHoldingHalfASurrogatePairIsRefused(String nameWithAnUnpairedSurrogate) {
    assertRefused(nameWithAnUnpairedSurrogate);
  }

  @ParameterizedTest
  @ValueSource(strings = {"invoice\u202efdp.exe", "left\u202aembedded", "right\u202bembedded", "pop\u202cped",
      "left\u202dforced", "isolate\u2066left", "isolate\u2067right", "isolate\u2068first", "isolate\u2069popped"})
  @DisplayName("a character that turns the direction of the text after it is refused: it can dress one name as another")
  void aNameHoldingADirectionOverrideEmbeddingOrIsolateIsRefused(String nameThatTurnsItsText) {
    assertRefused(nameThatTurnsItsText);
  }

  @ParameterizedTest
  @ValueSource(strings = {"zero\u200bwidth", "byte\ufefforder", "soft\u00adhyphen", "hangul\u115ffiller",
      "hangul\u1160filler", "hangul\u3164filler", "halfwidth\uffa0filler", "tag\udb40\udc41character", "first-tag\udb40\udc00", "last-tag\udb40\udc7f"})
  void aNameHoldingAnInvisibleCharacterNoNameNeedsIsRefused(String nameWithAnInvisibleCharacter) {
    assertRefused(nameWithAnInvisibleCharacter);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u200d", "\u200c\u200d", "\u200e\u200f", "\ufe00", "\ufe0f", "\u200d\ufe0f",
      "\udb40\udd00", "\udb40\uddef"})
  @DisplayName("a name of only joiners, direction marks and variation selectors shows nothing, and is refused")
  void aNameWithNoVisibleCharacterIsRefused(String invisibleName) {
    assertRefused(invisibleName);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645", "family \ud83d\udc68\u200d\ud83d\udc69",
      "heart \u2764\ufe0f", "mixed \u200eabc\u200f \u05d0", "narrow\u202fspace", "deprecated\u206aformat"})
  @DisplayName("joiners, variation selectors and direction marks are kept: Persian, emoji and mixed-direction names need them")
  void aNameHoldingAJoinerAVariationSelectorOrADirectionMarkIsKept(String nameThatNeedsThem) {
    assertThat(new ItemName(nameThatNeedsThem).text()).isEqualTo(nameThatNeedsThem);
  }

  @Test
  @DisplayName("a braille blank shows nothing alone and is a character of a braille text")
  void aBrailleBlankIsRefusedAloneAndKeptInsideAName() {
    assertRefused("\u2800");
    assertRefused("\u2800\u200d");
    assertThat(new ItemName("\u2801\u2800\u2803").text()).isEqualTo("\u2801\u2800\u2803");
  }

  @Test
  @DisplayName("an empty name is refused here too, though the contract's schema stops it first")
  void anEmptyNameIsRefused() {
    assertRefused("");
  }

  @Test
  @DisplayName("white space is judged by character, not by char: a name may end in a character outside the BMP")
  void aNameEndingInACharacterOutsideTheBasicPlaneIsKept() {
    String endsWithAnEmoji = "folder 📁";

    assertThat(new ItemName(endsWithAnEmoji).text()).isEqualTo(endsWithAnEmoji);
  }

  private static void assertRefused(String refusedName) {
    assertThatThrownBy(() -> new ItemName(refusedName))
        .isInstanceOfSatisfying(ProblemConditionException.class, refusal -> assertThat(refusal.getBody().getType())
            .isEqualTo(URI.create(ProblemTypes.INVALID_NAME)));
  }
}

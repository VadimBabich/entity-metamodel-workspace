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

@DisplayName("A tag's name")
class TagNameTest {

  private static final int LONGEST_NAME = 8;

  @ParameterizedTest
  @ValueSource(strings = {"Urgent", "two word", "naïve 文", "📁", "Q4-2026"})
  void aNameWithinTheRulesIsKeptAsTyped(String acceptedName) {
    assertThat(TagName.typed(acceptedName, LONGEST_NAME).text()).isEqualTo(acceptedName);
  }

  @ParameterizedTest
  @ValueSource(strings = {" Urgent", "Urgent ", "\tUrgent\n", "\u00a0Urgent\u3000"})
  void whiteSpaceAtEitherEndIsDropped(String typedName) {
    assertThat(TagName.typed(typedName, LONGEST_NAME).text()).isEqualTo("Urgent");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\u00a0\u3000", "tab\there", "nul\u0000", "a/b", "over\u202eride", "\u200b"})
  void aNameOutsideTheRulesOfAnItemsNameIsRefused(String refusedName) {
    assertRefused(refusedName, ProblemTypes.INVALID_NAME);
  }

  @Test
  void aNameOfTheGreatestLengthIsKept() {
    assertThat(TagName.typed("12345678", LONGEST_NAME).text()).hasSize(LONGEST_NAME);
  }

  @Test
  void aNameLongerThanTheGreatestLengthIsRefused() {
    assertRefused("123456789", ProblemTypes.TAG_NAME_TOO_LONG);
  }

  @Test
  @DisplayName("the length counts characters, so one outside the Basic Multilingual Plane counts once")
  void theLengthCountsCharacters() {
    String eightFolders = "📁".repeat(LONGEST_NAME);

    assertThat(TagName.typed(eightFolders, LONGEST_NAME).text()).isEqualTo(eightFolders);
  }

  @Test
  void theLengthIsMeasuredAfterTheTrim() {
    assertThat(TagName.typed("  12345678  ", LONGEST_NAME).text()).isEqualTo("12345678");
  }

  private static void assertRefused(String refusedName, String problemType) {
    assertThatThrownBy(() -> TagName.typed(refusedName, LONGEST_NAME))
        .isInstanceOfSatisfying(ProblemConditionException.class, refusal -> assertThat(refusal.getBody().getType())
            .isEqualTo(URI.create(problemType)));
  }
}

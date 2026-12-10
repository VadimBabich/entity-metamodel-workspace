package io.github.vadimbabich.workspace.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WireIdentifiersTest {

  @Test
  void aStoredIdTravelsAsItsDecimalText() {
    assertThat(WireIdentifiers.wireFormOf(42L)).isEqualTo("42");
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "1", "42", "9007199254740991", "123456789012345", "1234567890123456", "12345678901234567",
      "9223372036854775807"})
  void theCanonicalDecimalOfAPositiveLongNamesThatStoredId(String wireId) {
    assertThat(WireIdentifiers.storedIdOf(wireId)).isEqualTo(Long.parseLong(wireId));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "0", "02", "-1", "+2", "abc", "٤٢", " 2", "9223372036854775808", "12345678901234567890",
      "0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f", ""})
  void anyOtherTextNamesNoItem(String wireId) {
    assertThatThrownBy(() -> WireIdentifiers.storedIdOf(wireId))
        .isInstanceOfSatisfying(ProblemConditionException.class, refusal -> assertThat(refusal.getBody().getType())
            .hasToString(ProblemTypes.ITEM_NOT_FOUND));
  }
}

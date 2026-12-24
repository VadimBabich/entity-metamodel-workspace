package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The keys the application stores objects under")
class StorageKeysTest {

  @Test
  void aNewKeyNamesItsCompanyFirst() {
    String key = StorageKeys.newKeyOf(42);

    assertThat(key).startsWith("42/");
    assertThat(StorageKeys.companyOf(key)).hasValue(42);
  }

  @Test
  void twoKeysOfACompanyDiffer() {
    assertThat(StorageKeys.newKeyOf(1)).isNotEqualTo(StorageKeys.newKeyOf(1));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "exports/report.csv",
      "1/not-a-uuid",
      "0/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f",
      "-1/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f",
      "1/0190B8E4-5C3A-7D2E-9F10-2A3B4C5D6E7F",
      "1/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f/part",
      "x1/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f",
      "99999999999999999999/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f",
      "0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f",
      ""})
  @DisplayName("a key of any other form is not the application's")
  void aKeyOfAnyOtherFormIsNotTheApplications(String foreignKey) {
    assertThat(StorageKeys.companyOf(foreignKey)).isEmpty();
  }
}

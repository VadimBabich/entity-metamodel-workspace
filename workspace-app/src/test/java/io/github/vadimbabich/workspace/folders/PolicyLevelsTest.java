package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.AccessLevel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("A policy's level on the wire and in its row")
class PolicyLevelsTest {

  @ParameterizedTest
  @CsvSource({"NONE, 0", "LIST, 1", "READ, 2", "WRITE, 3", "DELETE, 4", "ASSIGN, 5"})
  @DisplayName("each level is stored as its rank, the number the access views compare, and read back from it")
  void eachLevelIsStoredAsItsRankAndReadBackFromIt(AccessLevel level, short storedLevel) {
    assertThat(PolicyLevels.storedLevelOf(level)).isEqualTo(storedLevel);
    assertThat(PolicyLevels.levelOf(storedLevel)).isEqualTo(level);
  }
}

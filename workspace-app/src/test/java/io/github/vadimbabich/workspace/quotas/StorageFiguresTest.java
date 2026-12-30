package io.github.vadimbabich.workspace.quotas;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.StorageState;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("What remains of a storage limit, and its state")
class StorageFiguresTest {

  private static final long LARGEST_LIMIT = 9_007_199_254_740_991L;

  @ParameterizedTest(name = "limit {0}, used {1}")
  @DisplayName("is judged on what remains")
  @CsvSource({
      "1000, 900, 100, NORMAL",
      "1000, 901, 99, NEARING",
      "1000, 990, 10, NEARING",
      "1000, 991, 9, CRITICAL",
      "1000, 1000, 0, EXCEEDED",
      "1000, 1001, 0, EXCEEDED",
      "0, 0, 0, EXCEEDED",
      "0, 1, 0, EXCEEDED",
      "1, 0, 1, NORMAL"})
  void isJudgedOnWhatRemains(long limitBytes, long usedBytes, long remainingBytes, StorageState state) {
    expect(limitBytes, usedBytes, remainingBytes, state);
  }

  @ParameterizedTest(name = "{0} remaining")
  @DisplayName("stays exact at the largest limit")
  @CsvSource({
      "9007199254740991, NORMAL",
      "900719925474100, NORMAL",
      "900719925474099, NEARING",
      "90071992547410, NEARING",
      "90071992547409, CRITICAL",
      "1, CRITICAL"})
  void staysExactAtTheLargestLimit(long remainingBytes, StorageState state) {
    expect(LARGEST_LIMIT, LARGEST_LIMIT - remainingBytes, remainingBytes, state);
  }

  @ParameterizedTest
  @CsvSource({"0", "9007199254740991"})
  void theLargestUsageLeavesNothing(long limitBytes) {
    expect(limitBytes, Long.MAX_VALUE, 0, StorageState.EXCEEDED);
  }

  private static void expect(long limitBytes, long usedBytes, long remainingBytes, StorageState state) {
    StorageFigures figures = new StorageFigures(new Allowance(limitBytes, usedBytes), 0);

    assertThat(figures.allowance().remainingBytes()).isEqualTo(remainingBytes);
    assertThat(figures.state()).isEqualTo(state);
  }
}

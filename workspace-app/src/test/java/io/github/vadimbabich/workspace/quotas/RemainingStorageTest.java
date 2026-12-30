package io.github.vadimbabich.workspace.quotas;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.vadimbabich.workspace.config.StorageQuotaExceededException;
import io.github.vadimbabich.workspace.config.StorageQuotaExceededException.Scope;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import java.util.OptionalLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("What remains under the storage limits")
class RemainingStorageTest {

  private static final Allowance PLENTY = new Allowance(1_000, 0);
  private static final Allowance TEN_LEFT = new Allowance(100, 90);
  private static final Allowance OVER_ITS_LIMIT = new Allowance(100, 150);

  @Test
  void takesExactlyTheRestOfEitherLimit() {
    expectRoomFor(10, new RemainingStorage(TEN_LEFT, PLENTY));
    expectRoomFor(10, new RemainingStorage(PLENTY, TEN_LEFT));
  }

  @Test
  void takesNotOneByteMoreThanTheCompanysRest() {
    expectRefusal(11, new RemainingStorage(TEN_LEFT, PLENTY), Scope.COMPANY, TEN_LEFT);
  }

  @Test
  void takesNotOneByteMoreThanTheUsersRest() {
    expectRefusal(11, new RemainingStorage(PLENTY, TEN_LEFT), Scope.USER, TEN_LEFT);
  }

  @Test
  @DisplayName("names the company when neither limit has room")
  void namesTheCompanyWhenNeitherLimitHasRoom() {
    expectRefusal(11, new RemainingStorage(TEN_LEFT, OVER_ITS_LIMIT), Scope.COMPANY, TEN_LEFT);
  }

  @Test
  @DisplayName("is nothing with a usage over the limit, and an empty body is left to its own refusal")
  void isNothingWithAUsageOverTheLimit() {
    RemainingStorage nothingLeft = new RemainingStorage(PLENTY, OVER_ITS_LIMIT);

    expectRefusal(1, nothingLeft, Scope.USER, OVER_ITS_LIMIT);
    expectRoomFor(0, nothingLeft);
  }

  private static void expectRoomFor(long newBytes, RemainingStorage remaining) {
    assertThatCode(() -> remaining.requireRoomFor(newBytes)).doesNotThrowAnyException();
    assertThatCode(() -> remaining.requireRoomForReceived(newBytes)).doesNotThrowAnyException();
  }

  // Bytes counted while they arrive are not the size of the file, so that refusal names none.
  private static void expectRefusal(long newBytes, RemainingStorage remaining, Scope scope, Allowance exceeded) {
    assertThatExceptionOfType(StorageQuotaExceededException.class)
        .isThrownBy(() -> remaining.requireRoomFor(newBytes))
        .returns(scope, StorageQuotaExceededException::scope)
        .returns(exceeded.limitBytes(), StorageQuotaExceededException::limitBytes)
        .returns(exceeded.usedBytes(), StorageQuotaExceededException::usedBytes)
        .returns(OptionalLong.of(newBytes), StorageQuotaExceededException::requestedBytes);
    assertThatExceptionOfType(StorageQuotaExceededException.class)
        .isThrownBy(() -> remaining.requireRoomForReceived(newBytes))
        .returns(scope, StorageQuotaExceededException::scope)
        .returns(OptionalLong.empty(), StorageQuotaExceededException::requestedBytes);
  }
}

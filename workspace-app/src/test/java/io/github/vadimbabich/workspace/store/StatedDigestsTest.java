package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StatedDigestsTest {

  // RFC 9530, appendix D: the SHA-256 of {"hello": "world"} and a line feed.
  private static final String HELLO_WORLD = "sha-256=:RK/0qy18MlBSVnWgjwz6lZEWjP/lF5HF9bvEF8FabDg=:";
  private static final String HELLO_WORLD_IN_HEX = "44aff4ab2d7c3250525675a08f0cfa9591168cffe51791c5f5bbc417c15a6c38";
  private static final String ANOTHER = "sha-256=:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=:";
  private static final String ANOTHER_ALGORITHM = "sha-512=:AAAA:";

  @Test
  void aStatedDigestIsComparedWithTheBytes() {
    assertThat(StatedDigests.of(HELLO_WORLD, null).agreeWith(HELLO_WORLD_IN_HEX)).isTrue();
    assertThat(StatedDigests.of(null, HELLO_WORLD).agreeWith(HELLO_WORLD_IN_HEX)).isTrue();
    assertThat(StatedDigests.of(ANOTHER, null).agreeWith(HELLO_WORLD_IN_HEX)).isFalse();
    assertThat(StatedDigests.of(HELLO_WORLD, ANOTHER).agreeWith(HELLO_WORLD_IN_HEX)).isFalse();
  }

  @Test
  void noDigestAndAnotherAlgorithmAgreeWithAnything() {
    assertThat(StatedDigests.of(null, null).agreeWith(HELLO_WORLD_IN_HEX)).isTrue();
    assertThat(StatedDigests.of(ANOTHER_ALGORITHM, null).agreeWith(HELLO_WORLD_IN_HEX)).isTrue();
  }

  @Test
  void theDigestIsFoundAmongOtherAlgorithms() {
    assertThat(StatedDigests.of(ANOTHER_ALGORITHM + ", " + ANOTHER, null).agreeWith(HELLO_WORLD_IN_HEX)).isFalse();
    assertThat(StatedDigests.of(HELLO_WORLD + "," + ANOTHER_ALGORITHM, null).agreeWith(HELLO_WORLD_IN_HEX)).isTrue();
  }

  @ParameterizedTest
  @DisplayName("a sha-256 that is no 32 bytes between colons is refused, not ignored")
  @ValueSource(strings = {
      "sha-256", "sha-256=", "sha-256=RK/0qy18MlBSVnWgjwz6lZEWjP/lF5HF9bvEF8FabDg=", "sha-256=:AAAA:",
      "sha-256=:not base64:", "sha-256=:", "sha-256=::"})
  void anUnreadableDigestIsRefused(String header) {
    assertThatThrownBy(() -> StatedDigests.of(header, null))
        .isInstanceOfSatisfying(ProblemConditionException.class,
            refusal -> assertThat(refusal.getBody().getType()).hasToString(ProblemTypes.INVALID_REQUEST));
  }
}

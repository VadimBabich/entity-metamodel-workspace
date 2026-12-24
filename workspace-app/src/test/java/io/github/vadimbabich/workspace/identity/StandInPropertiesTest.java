package io.github.vadimbabich.workspace.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class StandInPropertiesTest {

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void aRoleThatIsMissingOrBlankIsRefusedByNamingTheProperty(String role) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new StandInProperties(role))
        .withMessageContaining("workspace.identity.stand-in.role");
  }

  @Test
  void theConfiguredRoleIsKeptAsWritten() {
    assertThat(new StandInProperties("deputy").role()).isEqualTo("deputy");
  }
}

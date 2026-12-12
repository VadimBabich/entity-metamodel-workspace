package io.github.vadimbabich.workspace.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("An invalid part of a request, as one entry of a problem's errors")
class InvalidInputTest {

  @Test
  void anUndeclaredParameterIsNamedAndPointsNowhere() {
    InvalidInput undeclared = InvalidInput.undeclaredParameter("sizeGt");

    assertThat(undeclared.parameter()).isEqualTo("sizeGt");
    assertThat(undeclared.pointer()).isNull();
    assertThat(undeclared.detail()).isNotBlank();
  }
}

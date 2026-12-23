package io.github.vadimbabich.workspace.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

@DisplayName("How long a finished operation is kept")
class OperationPropertiesTest {

  @Test
  @DisplayName("seven days by default, and never no time at all")
  void sevenDaysByDefaultAndNeverNoTimeAtAll() {
    OperationProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.operations", OperationProperties.class);

    assertThat(unconfigured.retention()).hasDays(7);
    assertThat(new OperationProperties(Duration.ofMillis(1)).retention()).hasMillis(1);

    assertThatThrownBy(() -> new OperationProperties(Duration.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.operations.retention");
    assertThatThrownBy(() -> new OperationProperties(Duration.ofDays(-1)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.operations.retention");
  }
}

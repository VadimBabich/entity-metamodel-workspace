package io.github.vadimbabich.workspace.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Period;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

@DisplayName("The retention of the audit trail")
class AuditPropertiesTest {

  @ParameterizedTest
  @CsvSource({"1m, 1", "12m, 12", "2y, 24", "P18M, 18"})
  void wholeMonthsAreAccepted(String configured, int months) {
    assertThat(boundTo(Map.of("workspace.audit.retention", configured)).retention().toTotalMonths()).isEqualTo(months);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0m", "-1m", "30d", "12", "1m15d", "P1M-1D"})
  @DisplayName("nothing, less than nothing, and anything with days in it stop the start and name the setting")
  void anythingElseIsRefused(String configured) {
    assertThatThrownBy(() -> boundTo(Map.of("workspace.audit.retention", configured)))
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.audit.retention");
  }

  @Test
  void withoutAValueItIsTwelveMonths() {
    assertThat(boundTo(Map.of()).retention()).isEqualTo(Period.ofMonths(12));
    assertThat(boundTo(Map.of("workspace.audit.retention", "")).retention()).isEqualTo(Period.ofMonths(12));
  }

  private static AuditProperties boundTo(Map<String, String> configuration) {
    return new Binder(new MapConfigurationPropertySource(configuration))
        .bindOrCreate("workspace.audit", AuditProperties.class);
  }
}

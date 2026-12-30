package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.TestDatabase;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

class DatabaseOptionsTest {

  private static final String OPTIONS_PROPERTY = "spring.r2dbc.properties.options";
  private static final String DEPLOYED_TIMEOUT = "statement_timeout=20s";
  private static final String TEST_TIMEOUT = "statement_timeout=5s";

  @Test
  void theApplicationsConnectionsStartWithATwentySecondStatementTimeout() throws IOException {
    assertThat(deployedOptions()).contains(DEPLOYED_TIMEOUT);
  }

  @Test
  void theApplicationsConnectionsEndATransactionLeftIdleForFiveMinutes() throws IOException {
    assertThat(deployedOptions()).contains("idle_in_transaction_session_timeout=5min");
  }

  @Test
  void theIntegrationTestsChangeOnlyTheStatementTimeout() throws IOException {
    String deployedWithTheTestTimeout = deployedOptions().replace(DEPLOYED_TIMEOUT, TEST_TIMEOUT);

    assertThat(TestDatabase.APPLICATION_OPTIONS).isEqualTo(deployedWithTheTestTimeout);
  }

  private static String deployedOptions() throws IOException {
    FileSystemResource configuration = new FileSystemResource("src/main/resources/application.yaml");
    List<PropertySource<?>> documents = new YamlPropertySourceLoader().load("application", configuration);
    Object connectionOptions = documents.getFirst().getProperty(OPTIONS_PROPERTY);

    return String.valueOf(connectionOptions);
  }
}

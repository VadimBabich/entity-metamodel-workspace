package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DashboardsTest {

  private static final Path DASHBOARDS = Path.of("../deploy/compose/grafana/provisioning/dashboards/json");
  private static final Path COMPOSE_FILE = Path.of("../deploy/compose/compose.yaml");
  private static final Duration SCRAPE_INTERVAL = Duration.ofSeconds(15);

  @Test
  void noDashboardRefreshesFasterThanPrometheusScrapes() throws IOException {
    List<Path> dashboards = dashboardFiles();

    assertThat(dashboards).isNotEmpty();

    for (Path dashboard : dashboards) {
      JsonNode definition = JsonMapper.builder().build().readTree(Files.readString(dashboard));
      Duration refresh = secondsOf(definition.path("refresh").asString());

      assertThat(refresh).as(dashboard.getFileName().toString()).isGreaterThanOrEqualTo(SCRAPE_INTERVAL);
    }
  }

  @Test
  void grafanaRefusesARefreshFasterThanPrometheusScrapes() throws IOException {
    Map<?, ?> compose = new Yaml().load(Files.readString(COMPOSE_FILE));
    Map<?, ?> services = (Map<?, ?>) compose.get("services");
    Map<?, ?> grafana = (Map<?, ?>) services.get("grafana");
    Map<?, ?> environment = (Map<?, ?>) grafana.get("environment");
    String minimumRefresh = String.valueOf(environment.get("GF_DASHBOARDS_MIN_REFRESH_INTERVAL"));

    assertThat(secondsOf(minimumRefresh)).isEqualTo(SCRAPE_INTERVAL);
  }

  private static List<Path> dashboardFiles() throws IOException {
    try (Stream<Path> files = Files.list(DASHBOARDS)) {
      return files.filter(file -> file.toString().endsWith(".json")).toList();
    }
  }

  private static Duration secondsOf(String interval) {
    assertThat(interval).matches("\\d+s");

    String seconds = interval.substring(0, interval.length() - 1);

    return Duration.ofSeconds(Long.parseLong(seconds));
  }
}

package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class ScheduledJobsTest {

  private static final Path APPLICATION_CONFIGURATION = Path.of("src/main/resources/application.yaml");
  private static final Path MAIN_SOURCES = Path.of("src/main/java");
  private static final Pattern SCHEDULED_METHOD = Pattern.compile("^\\s*@Scheduled\\(", Pattern.MULTILINE);

  @Test
  @DisplayName("every scheduled job has a thread of its own: a job that takes long holds up no other")
  void everyScheduledJobHasAThreadOfItsOwn() throws IOException {
    assertThat(scheduledMethods()).isPositive();
    assertThat(configuredSchedulerThreads()).isEqualTo(scheduledMethods());
  }

  private static int scheduledMethods() throws IOException {
    int scheduledMethods = 0;

    for (Path source : mainSources()) {
      Matcher scheduled = SCHEDULED_METHOD.matcher(Files.readString(source));

      while (scheduled.find()) {
        scheduledMethods++;
      }
    }

    return scheduledMethods;
  }

  private static List<Path> mainSources() throws IOException {
    try (Stream<Path> sources = Files.walk(MAIN_SOURCES)) {
      return sources.filter(source -> source.toString().endsWith(".java")).toList();
    }
  }

  private static int configuredSchedulerThreads() throws IOException {
    Map<String, Object> configuration = new Yaml().load(Files.readString(APPLICATION_CONFIGURATION));
    Object poolSize = valueAt(configuration, "spring", "task", "scheduling", "pool", "size");

    assertThat(poolSize).as("spring.task.scheduling.pool.size").isInstanceOf(Integer.class);

    return (Integer) poolSize;
  }

  private static Object valueAt(Map<String, Object> configuration, String... path) {
    Object found = configuration;

    for (String key : path) {
      if (!(found instanceof Map<?, ?> section)) {
        return "nothing at " + String.join(".", path);
      }

      found = section.get(key);
    }

    return found;
  }
}

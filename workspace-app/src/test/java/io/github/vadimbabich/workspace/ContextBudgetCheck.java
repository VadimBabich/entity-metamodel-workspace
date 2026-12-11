package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import io.github.vadimbabich.workspace.support.ContextConfigurationRecorder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

// No forked JVM sees every context, so Failsafe runs this check alone afterwards, over what each JVM recorded. Its name
// ends in neither Test nor IT, so only that run picks it up.
class ContextBudgetCheck {

  private static final String BUDGET_PROPERTY = "it.context-budget";
  private static final String SUMMARY_PROPERTY = "it.forked-summary";
  private static final Pattern COMPLETED = Pattern.compile("<completed>(\\d+)</completed>");

  @Test
  void theIntegrationTestsStayWithinTheContextBudget() throws IOException {
    int budget = budget();
    int completedTests = completedIntegrationTests();

    List<List<String>> contextsPerJvm = contextsPerJvm(recordFiles());
    Set<String> configurations = distinctConfigurations(contextsPerJvm);
    int mostContextsInOneJvm = mostContextsInOneJvm(contextsPerJvm);

    writeStatistics(configurations.size(), budget, contextsPerJvm.size());

    if (completedTests > 0) {
      assertThat(configurations)
          .as("%d integration tests ran but no JVM recorded a context: the recorder is not registered", completedTests)
          .isNotEmpty();
    }

    assertThat(configurations)
        .as("distinct context configurations across every JVM, against %s; a new test configuration raises %s in the"
            + " same commit", BUDGET_PROPERTY, BUDGET_PROPERTY)
        .hasSizeLessThanOrEqualTo(budget);

    assertThat(mostContextsInOneJvm)
        .as("contexts created in one JVM, reloads and configurations that read alike included, against %s",
            BUDGET_PROPERTY)
        .isLessThanOrEqualTo(budget);
  }

  private static int budget() {
    String configuredBudget = requiredProperty(BUDGET_PROPERTY);

    try {
      return Integer.parseInt(configuredBudget.trim());
    } catch (NumberFormatException _) {
      return fail("the system property %s is not a number: '%s'", BUDGET_PROPERTY, configuredBudget);
    }
  }

  private static int completedIntegrationTests() throws IOException {
    Path summary = Path.of(requiredProperty(SUMMARY_PROPERTY));

    if (!Files.isRegularFile(summary)) {
      return fail("the integration tests' summary %s is missing; this check runs after them", summary);
    }

    Matcher completedCount = COMPLETED.matcher(Files.readString(summary));

    if (!completedCount.find()) {
      return fail("the integration tests' summary %s names no completed count", summary);
    }

    return Integer.parseInt(completedCount.group(1));
  }

  private static String requiredProperty(String name) {
    String configuredValue = System.getProperty(name);

    if (configuredValue == null) {
      return fail("the system property %s is not set; Failsafe's configuration passes it", name);
    }

    return configuredValue;
  }

  private static List<Path> recordFiles() throws IOException {
    if (!Files.isDirectory(ContextConfigurationRecorder.RECORD_DIRECTORY)) {
      return List.of();
    }

    try (Stream<Path> files = Files.list(ContextConfigurationRecorder.RECORD_DIRECTORY)) {
      return files.sorted().toList();
    }
  }

  private static List<List<String>> contextsPerJvm(List<Path> recordFiles) throws IOException {
    List<List<String>> contextsPerJvm = new ArrayList<>();

    for (Path recordFile : recordFiles) {
      contextsPerJvm.add(Files.readAllLines(recordFile));
    }

    return contextsPerJvm;
  }

  private static Set<String> distinctConfigurations(List<List<String>> contextsPerJvm) {
    Set<String> configurations = new TreeSet<>();

    for (List<String> contextsOfOneJvm : contextsPerJvm) {
      configurations.addAll(contextsOfOneJvm);
    }

    return configurations;
  }

  private static int mostContextsInOneJvm(List<List<String>> contextsPerJvm) {
    int mostContexts = 0;

    for (List<String> contextsOfOneJvm : contextsPerJvm) {
      mostContexts = Math.max(mostContexts, contextsOfOneJvm.size());
    }

    return mostContexts;
  }

  private static void writeStatistics(int configurationCount, int budget, int jvmCount) throws IOException {
    String statistics = "configurations=" + configurationCount
        + " budget=" + budget
        + " jvms=" + jvmCount
        + System.lineSeparator();

    Files.writeString(Path.of("target", "context-cache.txt"), statistics);
  }
}

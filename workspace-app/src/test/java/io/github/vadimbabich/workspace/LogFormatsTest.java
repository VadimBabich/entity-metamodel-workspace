package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;
import org.yaml.snakeyaml.Yaml;

class LogFormatsTest {

  private static final Path APPLICATION_CONFIGURATION = Path.of("src/main/resources/application.yaml");
  private static final Path MAIN_SOURCES = Path.of("src/main/java");
  private static final Path LOGGING_DOCUMENT = Path.of("../docs/logging.md");
  private static final Pattern KEY_IN_CODE = Pattern.compile("addKeyValue\\(\\s*\"([^\"]+)\"");
  private static final Pattern KEY_VALUE_CALL = Pattern.compile("addKeyValue\\(");
  private static final Pattern LOG_CALL = Pattern.compile("\\.log\\(");
  private static final Pattern LITERAL_LOG_CALL = Pattern.compile("\\.log\\(\"[^\"]*\"\\)");
  private static final Pattern ERROR_KEY_IN_CODE = Pattern.compile("addKeyValue\\(\\s*\"error\\.");
  private static final Pattern CAUSE_CALL = Pattern.compile("\\.setCause\\(");
  private static final Pattern KEY_IN_DOCUMENT = Pattern.compile("^\\| `([^`]+)` \\|", Pattern.MULTILINE);

  @Test
  void theDeveloperConsoleShowsEveryKeyValueAndKeepsALineBreakFromForgingALine() throws IOException {
    LoggerContext loggerContext = new LoggerContext();
    PatternLayout consoleLayout = new PatternLayout();
    consoleLayout.setContext(loggerContext);
    consoleLayout.setPattern(committedConsolePattern());
    consoleLayout.start();

    LoggingEvent event = new LoggingEvent(
        LogFormatsTest.class.getName(), loggerContext.getLogger("probe"), Level.INFO, "query\r\nforged line", null,
        null);
    event.addKeyValuePair(new KeyValuePair("sqlPreview", "SELECT 1\n  $1 = <redacted>"));

    String consoleLine = consoleLayout.doLayout(event);

    assertThat(consoleLine.stripTrailing()).doesNotContain("\n", "\r");
    assertThat(consoleLine).contains("query\\n\\nforged line", "sqlPreview=\"SELECT 1\\n  $1 = <redacted>\"");
  }

  @Test
  void theLoggingDocumentListsExactlyTheKeysTheCodeLogs() throws IOException {
    Set<String> documentedKeys = matchesIn(Files.readString(LOGGING_DOCUMENT), KEY_IN_DOCUMENT);
    Set<String> loggedKeys = new HashSet<>();

    for (Path source : mainSources()) {
      loggedKeys.addAll(matchesIn(Files.readString(source), KEY_IN_CODE));
    }

    assertThat(loggedKeys).isNotEmpty();
    assertThat(documentedKeys).isEqualTo(loggedKeys);
  }

  @Test
  void everyLineHasALiteralMessageAndLiteralKeys() throws IOException {
    for (Path source : mainSources()) {
      String code = Files.readString(source);

      assertThat(LOG_CALL.matcher(code).results().count())
          .as("%s: .log( calls that take one string literal", source)
          .isEqualTo(LITERAL_LOG_CALL.matcher(code).results().count());
      assertThat(KEY_VALUE_CALL.matcher(code).results().count())
          .as("%s: addKeyValue( calls whose key is a string literal", source)
          .isEqualTo(KEY_IN_CODE.matcher(code).results().count());
    }
  }

  @Test
  void noSourceCombinesACauseWithAnErrorKeyBecauseTheEcsLineWouldBeDropped() throws IOException {
    for (Path source : mainSources()) {
      String code = Files.readString(source);
      boolean logsACause = CAUSE_CALL.matcher(code).find();
      boolean logsAnErrorKey = ERROR_KEY_IN_CODE.matcher(code).find();

      assertThat(logsACause && logsAnErrorKey)
          .as("%s: setCause and an error.* key write the error member twice", source)
          .isFalse();
    }
  }

  private static String committedConsolePattern() throws IOException {
    Map<?, ?> configuration = new Yaml().load(Files.readString(APPLICATION_CONFIGURATION));
    Map<?, ?> logging = (Map<?, ?>) configuration.get("logging");
    Map<?, ?> pattern = (Map<?, ?>) logging.get("pattern");

    return (String) pattern.get("console");
  }

  private static List<Path> mainSources() throws IOException {
    try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
      return paths.filter(path -> path.toString().endsWith(".java")).toList();
    }
  }

  private static Set<String> matchesIn(String text, Pattern keyPattern) {
    Set<String> keys = new HashSet<>();
    Matcher matcher = keyPattern.matcher(text);

    while (matcher.find()) {
      keys.add(matcher.group(1));
    }

    return keys;
  }
}

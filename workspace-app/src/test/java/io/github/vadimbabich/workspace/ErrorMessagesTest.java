package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class ErrorMessagesTest {

  private static final Path DEFAULT_BUNDLE = Path.of("src/main/resources/messages.properties");

  @Test
  void noErrorMessageIsATemplateThatRequestDataCouldFill() throws IOException {
    Properties messages = defaultBundle();

    assertThat(messages).isNotEmpty();

    for (String key : messages.stringPropertyNames()) {
      assertThat(messages.getProperty(key))
          .as("message %s", key)
          .doesNotContain("{")
          .doesNotContain("$");
    }
  }

  private static Properties defaultBundle() throws IOException {
    Properties messages = new Properties();

    try (Reader bundle = Files.newBufferedReader(DEFAULT_BUNDLE, StandardCharsets.UTF_8)) {
      messages.load(bundle);
    }

    return messages;
  }
}

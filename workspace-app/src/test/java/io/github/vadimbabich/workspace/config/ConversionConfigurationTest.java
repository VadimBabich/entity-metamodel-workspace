package io.github.vadimbabich.workspace.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import io.github.vadimbabich.workspace.config.ConversionConfiguration.JsonToUserMetadataConverter;
import io.github.vadimbabich.workspace.config.ConversionConfiguration.UserMetadataToJsonConverter;
import io.github.vadimbabich.workspace.domain.UserMetadata;
import io.r2dbc.postgresql.codec.Json;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("An item's metadata is stored as a JSON object and read back unchanged")
class ConversionConfigurationTest {

  @Test
  @DisplayName("pairs written and read back are the same pairs, whatever characters they hold")
  void pairsWrittenAndReadBackAreTheSamePairs() {
    UserMetadata metadata = new UserMetadata(Map.of(
        "project", "apollo",
        "note", "say \"hi\"",
        "source", "https://example.org/a?b=c:d",
        "mood", "😀",
        "empty", ""));

    Json storedMetadata = UserMetadataToJsonConverter.INSTANCE.convert(metadata);
    UserMetadata readBack = JsonToUserMetadataConverter.INSTANCE.convert(storedMetadata);

    assertThat(readBack).isEqualTo(metadata);
  }

  @Test
  @DisplayName("an item without pairs is stored as an empty object, the column's default")
  void anItemWithoutPairsIsStoredAsAnEmptyObject() {
    Json storedMetadata = UserMetadataToJsonConverter.INSTANCE.convert(new UserMetadata(Map.of()));

    assertThat(storedMetadata.asString()).isEqualTo("{}");
  }

  @Test
  @DisplayName("an object the database stored reads as its pairs")
  void anObjectTheDatabaseStoredReadsAsItsPairs() {
    Json storedMetadata = Json.of("{\"project\": \"apollo\", \"status\": \"draft\"}");

    UserMetadata metadata = JsonToUserMetadataConverter.INSTANCE.convert(storedMetadata);

    assertThat(metadata.pairs()).containsOnly(entry("project", "apollo"), entry("status", "draft"));
  }
}

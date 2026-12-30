package io.github.vadimbabich.workspace.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import io.github.vadimbabich.workspace.config.ConversionConfiguration.AuditMembersToJsonConverter;
import io.github.vadimbabich.workspace.config.ConversionConfiguration.JsonToAuditMembersConverter;
import io.github.vadimbabich.workspace.config.ConversionConfiguration.JsonToRequiredAttributesConverter;
import io.github.vadimbabich.workspace.config.ConversionConfiguration.JsonToUserMetadataConverter;
import io.github.vadimbabich.workspace.config.ConversionConfiguration.RequiredAttributesToJsonConverter;
import io.github.vadimbabich.workspace.config.ConversionConfiguration.UserMetadataToJsonConverter;
import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.domain.UserMetadata;
import io.r2dbc.postgresql.codec.Json;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Metadata, a policy's attributes and an audit record's members are JSON objects and read back unchanged")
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

  @Test
  @DisplayName("a policy for one user is stored under the key the caller's attributes carry, and read back as that user")
  void aPolicyForOneUserIsStoredUnderTheCallersAttributeKey() {
    RequiredAttributes forOneUser = RequiredAttributes.ofUser("say \"hi\"");

    Json storedAttributes = RequiredAttributesToJsonConverter.INSTANCE.convert(forOneUser);
    RequiredAttributes readBack = JsonToRequiredAttributesConverter.INSTANCE.convert(storedAttributes);

    assertThat(storedAttributes.asString()).isEqualTo("{\"sub\":\"say \\\"hi\\\"\"}");
    assertThat(readBack).isEqualTo(forOneUser);
    assertThat(readBack.subject()).contains("say \"hi\"");
  }

  @Test
  @DisplayName("a policy for everyone is stored as an empty object, which every caller's attributes contain")
  void aPolicyForEveryoneIsStoredAsAnEmptyObject() {
    Json storedAttributes = RequiredAttributesToJsonConverter.INSTANCE.convert(RequiredAttributes.ofEveryone());
    RequiredAttributes readBack = JsonToRequiredAttributesConverter.INSTANCE.convert(Json.of("{}"));

    assertThat(storedAttributes.asString()).isEqualTo("{}");
    assertThat(readBack).isEqualTo(RequiredAttributes.ofEveryone());
    assertThat(readBack.subject()).isEmpty();
  }

  @Test
  @DisplayName("an audit record's text, number, object and null are read as such, and written back unchanged")
  void anAuditRecordsMembersKeepTheirTypes() {
    Json storedMembers = Json.of("""
        {"name":"Projects","level":3,"attributes":{"sub":"sub-heidi"},"deleted_at":null}""");

    AuditMembers members = JsonToAuditMembersConverter.INSTANCE.convert(storedMembers);
    Json writtenBack = AuditMembersToJsonConverter.INSTANCE.convert(members);

    assertThat(members.members()).containsExactly(
        entry("name", "Projects"), entry("level", 3), entry("attributes", Map.of("sub", "sub-heidi")),
        entry("deleted_at", null));
    assertThat(writtenBack.asString()).isEqualTo(storedMembers.asString());
  }
}

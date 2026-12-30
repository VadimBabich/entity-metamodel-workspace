package io.github.vadimbabich.workspace.config;

import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.domain.UserMetadata;
import io.r2dbc.postgresql.codec.Json;
import io.r2dbc.spi.ConnectionFactory;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.data.r2dbc.convert.R2dbcCustomConversions;
import org.springframework.data.r2dbc.dialect.DialectResolver;
import org.springframework.data.r2dbc.dialect.R2dbcDialect;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// The application's one set of stored-value converters: Spring Boot backs off its own conversions bean for this one,
// so a converter registered anywhere else is never used. Without its converters the mapping would take a record
// stored as JSON for a nested entity, which R2DBC cannot read.
@Configuration(proxyBeanMethods = false)
class ConversionConfiguration {

  // Its own mapper, not the HTTP one: the stored format must not change when the API's JSON settings do.
  private static final JsonMapper STORED_JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, String>> STRING_PAIRS = new TypeReference<>() {
  };
  private static final TypeReference<Map<String, @Nullable Object>> MEMBERS = new TypeReference<>() {
  };

  @Bean
  R2dbcCustomConversions r2dbcCustomConversions(ConnectionFactory connectionFactory) {
    R2dbcDialect dialect = DialectResolver.getDialect(connectionFactory);

    return R2dbcCustomConversions.of(
        dialect,
        JsonToUserMetadataConverter.INSTANCE,
        UserMetadataToJsonConverter.INSTANCE,
        JsonToRequiredAttributesConverter.INSTANCE,
        RequiredAttributesToJsonConverter.INSTANCE,
        JsonToAuditMembersConverter.INSTANCE,
        AuditMembersToJsonConverter.INSTANCE);
  }

  @ReadingConverter
  enum JsonToUserMetadataConverter implements Converter<Json, UserMetadata> {
    INSTANCE;

    @Override
    public UserMetadata convert(Json storedMetadata) {
      return new UserMetadata(pairsIn(storedMetadata));
    }
  }

  @WritingConverter
  enum UserMetadataToJsonConverter implements Converter<UserMetadata, Json> {
    INSTANCE;

    @Override
    public Json convert(UserMetadata metadata) {
      return jsonOf(metadata.pairs());
    }
  }

  @ReadingConverter
  enum JsonToRequiredAttributesConverter implements Converter<Json, RequiredAttributes> {
    INSTANCE;

    @Override
    public RequiredAttributes convert(Json storedAttributes) {
      return new RequiredAttributes(pairsIn(storedAttributes));
    }
  }

  @WritingConverter
  enum RequiredAttributesToJsonConverter implements Converter<RequiredAttributes, Json> {
    INSTANCE;

    @Override
    public Json convert(RequiredAttributes attributes) {
      return jsonOf(attributes.pairs());
    }
  }

  @ReadingConverter
  enum JsonToAuditMembersConverter implements Converter<Json, AuditMembers> {
    INSTANCE;

    @Override
    public AuditMembers convert(Json storedMembers) {
      return new AuditMembers(STORED_JSON.readValue(storedMembers.asString(), MEMBERS));
    }
  }

  // No entity with such a member is ever written, but without this converter the library leaves the member's column out
  // of every select, without an error.
  @WritingConverter
  enum AuditMembersToJsonConverter implements Converter<AuditMembers, Json> {
    INSTANCE;

    @Override
    public Json convert(AuditMembers auditMembers) {
      return jsonOf(auditMembers.members());
    }
  }

  private static Map<String, String> pairsIn(Json storedPairs) {
    return STORED_JSON.readValue(storedPairs.asString(), STRING_PAIRS);
  }

  private static Json jsonOf(Map<String, ?> members) {
    String storedMembers = STORED_JSON.writeValueAsString(members);

    return Json.of(storedMembers);
  }
}

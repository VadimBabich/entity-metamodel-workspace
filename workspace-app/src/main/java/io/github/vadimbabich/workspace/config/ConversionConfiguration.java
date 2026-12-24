package io.github.vadimbabich.workspace.config;

import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.domain.UserMetadata;
import io.r2dbc.postgresql.codec.Json;
import io.r2dbc.spi.ConnectionFactory;
import java.util.Map;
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

  @Bean
  R2dbcCustomConversions r2dbcCustomConversions(ConnectionFactory connectionFactory) {
    R2dbcDialect dialect = DialectResolver.getDialect(connectionFactory);

    return R2dbcCustomConversions.of(
        dialect,
        JsonToUserMetadataConverter.INSTANCE,
        UserMetadataToJsonConverter.INSTANCE,
        JsonToRequiredAttributesConverter.INSTANCE,
        RequiredAttributesToJsonConverter.INSTANCE);
  }

  @ReadingConverter
  enum JsonToUserMetadataConverter implements Converter<Json, UserMetadata> {
    INSTANCE;

    @Override
    public UserMetadata convert(Json storedMetadata) {
      Map<String, String> pairs = STORED_JSON.readValue(storedMetadata.asString(), STRING_PAIRS);

      return new UserMetadata(pairs);
    }
  }

  @WritingConverter
  enum UserMetadataToJsonConverter implements Converter<UserMetadata, Json> {
    INSTANCE;

    @Override
    public Json convert(UserMetadata metadata) {
      String storedMetadata = STORED_JSON.writeValueAsString(metadata.pairs());

      return Json.of(storedMetadata);
    }
  }

  @ReadingConverter
  enum JsonToRequiredAttributesConverter implements Converter<Json, RequiredAttributes> {
    INSTANCE;

    @Override
    public RequiredAttributes convert(Json storedAttributes) {
      Map<String, String> pairs = STORED_JSON.readValue(storedAttributes.asString(), STRING_PAIRS);

      return new RequiredAttributes(pairs);
    }
  }

  @WritingConverter
  enum RequiredAttributesToJsonConverter implements Converter<RequiredAttributes, Json> {
    INSTANCE;

    @Override
    public Json convert(RequiredAttributes attributes) {
      String storedAttributes = STORED_JSON.writeValueAsString(attributes.pairs());

      return Json.of(storedAttributes);
    }
  }
}

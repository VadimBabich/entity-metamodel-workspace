package io.github.vadimbabich.workspace.config;

import io.github.vadimbabich.workspace.contract.api.AuditApi;
import io.github.vadimbabich.workspace.contract.api.PoliciesApi;
import io.github.vadimbabich.workspace.contract.api.StorageApi;
import io.github.vadimbabich.workspace.contract.api.UsersApi;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
@EnableReactiveMethodSecurity
class SecurityConfiguration {

  private static final String LOWEST_API_ROLE = RoleNames.LIST;
  private static final String LOWEST_WRITING_ROLE = RoleNames.WRITE;
  private static final String POLICY_SETTING_ROLE = RoleNames.ASSIGN;
  private static final String API = "/api/**";
  private static final String[] READS_OF_THE_ADMINISTRATOR = {
      StorageApi.PATH_GET_COMPANY_USAGE, StorageApi.PATH_LIST_USER_USAGE, AuditApi.PATH_LIST_AUDIT_RECORDS};
  private static final String[] API_DOCUMENTATION = {
      "/openapi/workspace.yaml", "/docs/index.html", "/docs/swagger-initializer.js",
      "/webjars/swagger-ui/swagger-ui-bundle.js", "/webjars/swagger-ui/swagger-ui-standalone-preset.js",
      "/webjars/swagger-ui/swagger-ui.css"};

  // The chain also applies on the unpublished management port, so health, info and the scrape stay open by path.
  // The API's lowest role is required before the caller is resolved, so a token without a role gets no user row.
  // The generated interface checks each operation's role only after matching the body's media type, so the roles of
  // changing operations are required here too: a caller without one would get 415, not 403.
  @Bean
  SecurityWebFilterChain apiSecurity(
      ServerHttpSecurity http,
      ServerAuthenticationEntryPoint authenticationEntryPoint,
      ServerAccessDeniedHandler accessDeniedHandler,
      Converter<Jwt, Mono<AbstractAuthenticationToken>> tokenRoles,
      WebEndpointProperties webEndpoints) {
    String managementBasePath = webEndpoints.getBasePath();

    return http
        .csrf(ServerHttpSecurity.CsrfSpec::disable)
        .headers(SecurityConfiguration::forbidFraming)
        .authorizeExchange(exchanges -> authorizeByToken(exchanges, managementBasePath))
        .exceptionHandling(handling -> refuseWithProblems(handling, authenticationEntryPoint, accessDeniedHandler))
        .oauth2ResourceServer(server -> acceptBearerTokens(server, authenticationEntryPoint, tokenRoles))
        .build();
  }

  private static void authorizeByToken(ServerHttpSecurity.AuthorizeExchangeSpec exchanges, String managementBasePath) {
    exchanges
        .pathMatchers(
            managementBasePath + "/health/**",
            managementBasePath + "/prometheus",
            managementBasePath + "/info")
        .permitAll();

    exchanges
        .pathMatchers(HttpMethod.GET, API_DOCUMENTATION)
        .permitAll();

    exchanges
        .pathMatchers(HttpMethod.GET, READS_OF_THE_ADMINISTRATOR)
        .hasAuthority(RoleNames.ADMINISTRATOR);

    exchanges
        .pathMatchers(HttpMethod.HEAD, READS_OF_THE_ADMINISTRATOR)
        .hasAuthority(RoleNames.ADMINISTRATOR);

    exchanges
        .pathMatchers(HttpMethod.GET, API)
        .hasAuthority(LOWEST_API_ROLE);

    exchanges
        .pathMatchers(HttpMethod.HEAD, API)
        .hasAuthority(LOWEST_API_ROLE);

    exchanges
        .pathMatchers(HttpMethod.PUT, PoliciesApi.PATH_REPLACE_ITEM_POLICIES, PoliciesApi.PATH_HAND_OVER_ITEM)
        .hasAuthority(POLICY_SETTING_ROLE);

    exchanges
        .pathMatchers(
            HttpMethod.POST, UsersApi.PATH_CHANGE_USER_STATUS, StorageApi.PATH_CHANGE_USER_STORAGE_LIMIT)
        .hasAuthority(RoleNames.ADMINISTRATOR);

    exchanges
        .pathMatchers(HttpMethod.PUT, StorageApi.PATH_SET_COMPANY_STORAGE_LIMIT)
        .hasAuthority(RoleNames.ADMINISTRATOR);

    exchanges
        .pathMatchers(API)
        .hasAuthority(LOWEST_WRITING_ROLE);

    exchanges
        .anyExchange()
        .authenticated();
  }

  private static void refuseWithProblems(
      ServerHttpSecurity.ExceptionHandlingSpec handling,
      ServerAuthenticationEntryPoint authenticationEntryPoint,
      ServerAccessDeniedHandler accessDeniedHandler) {
    handling
        .authenticationEntryPoint(authenticationEntryPoint)
        .accessDeniedHandler(accessDeniedHandler);
  }

  private static void acceptBearerTokens(
      ServerHttpSecurity.OAuth2ResourceServerSpec server,
      ServerAuthenticationEntryPoint authenticationEntryPoint,
      Converter<Jwt, Mono<AbstractAuthenticationToken>> tokenRoles) {
    server
        .authenticationEntryPoint(authenticationEntryPoint)
        .jwt(jwt -> jwt.jwtAuthenticationConverter(tokenRoles));
  }

  private static void forbidFraming(ServerHttpSecurity.HeaderSpec headers) {
    headers.contentSecurityPolicy(policy -> policy.policyDirectives("frame-ancestors 'none'"));
  }
}

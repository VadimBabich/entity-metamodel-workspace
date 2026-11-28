package io.github.vadimbabich.workspace.identity;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

// Without a configured roles claim path, roles are read where Keycloak puts a client's roles:
// resource_access.<api client>.roles.
@ConfigurationProperties("workspace.identity.tokens")
record TokenProperties(String apiClient, List<String> authorizedParties, List<String> rolesClaimPath) {

  private static final String KEYCLOAK_CLIENT_ACCESS = "resource_access";
  private static final String KEYCLOAK_ROLES = "roles";

  TokenProperties(String apiClient, List<String> authorizedParties, @Nullable List<String> rolesClaimPath) {
    this.apiClient = apiClient;
    this.authorizedParties = List.copyOf(authorizedParties);
    this.rolesClaimPath = configuredOrKeycloakPath(rolesClaimPath, apiClient);
  }

  private static List<String> configuredOrKeycloakPath(@Nullable List<String> configuredPath, String apiClient) {
    if (configuredPath == null || configuredPath.isEmpty()) {
      return List.of(KEYCLOAK_CLIENT_ACCESS, apiClient, KEYCLOAK_ROLES);
    }

    return List.copyOf(configuredPath);
  }
}

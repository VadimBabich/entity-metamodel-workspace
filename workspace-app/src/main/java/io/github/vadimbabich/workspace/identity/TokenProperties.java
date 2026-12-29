package io.github.vadimbabich.workspace.identity;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("workspace.identity.tokens")
record TokenProperties(String apiClient, List<String> authorizedParties) {

  TokenProperties {
    authorizedParties = List.copyOf(authorizedParties);
  }
}

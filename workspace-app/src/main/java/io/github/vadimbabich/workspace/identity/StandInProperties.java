package io.github.vadimbabich.workspace.identity;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

// The role is one of the API client's, given in the identity provider like any other; its name is the product's
// choice and so is read from the committed configuration.
@ConfigurationProperties("workspace.identity.stand-in")
record StandInProperties(String role) {

  StandInProperties(@Nullable String role) {
    if (role == null || role.isBlank()) {
      throw new IllegalArgumentException("workspace.identity.stand-in.role must name the stand-in's role");
    }

    this.role = role;
  }
}

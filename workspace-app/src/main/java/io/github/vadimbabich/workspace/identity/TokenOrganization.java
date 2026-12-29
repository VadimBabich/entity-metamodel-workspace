package io.github.vadimbabich.workspace.identity;

import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.jwt.Jwt;

// The entry stays untyped: a malformed one gives no role but still names the company.
record TokenOrganization(String alias, @Nullable Object entry) {

  private static final String ORGANIZATION = "organization";

  static TokenOrganization from(Jwt token) {
    Object organizationClaim = token.getClaims().get(ORGANIZATION);

    if (!(organizationClaim instanceof Map<?, ?> entriesByAlias)) {
      throw new CallerRefusedException("the token names no organization");
    }

    if (entriesByAlias.size() != 1) {
      throw new CallerRefusedException("the token must name exactly one organization");
    }

    Map.Entry<?, ?> onlyOrganization = entriesByAlias.entrySet().iterator().next();
    String alias = String.valueOf(onlyOrganization.getKey());

    return new TokenOrganization(alias, onlyOrganization.getValue());
  }
}

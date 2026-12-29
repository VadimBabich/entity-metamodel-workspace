package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.config.RoleNames;
import io.github.vadimbabich.workspace.web.error.RefusedValidTokenException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Only the company's entry counts: a role at the token's top level would hold in every company. Realm and client roles
// stay apart, so a client role named like the administrator's opens nothing.
@Component
class TokenRolesConverter implements Converter<Jwt, Mono<AbstractAuthenticationToken>> {

  private static final String ROLES = "roles";
  private static final List<String> REALM_ROLES_CLAIM_PATH = List.of("realm_access", ROLES);

  private final List<String> apiRolesClaimPath;

  TokenRolesConverter(TokenProperties tokens) {
    this.apiRolesClaimPath = List.of("resource_access", tokens.apiClient(), ROLES);
  }

  // The security chain answers only an authentication exception with 401.
  @Override
  public Mono<AbstractAuthenticationToken> convert(Jwt token) {
    return Mono.fromSupplier(() -> authenticationOf(token))
        .onErrorMap(CallerRefusedException.class,
            refusal -> new RefusedValidTokenException(refusal.getMessage(), token.getSubject()));
  }

  private AbstractAuthenticationToken authenticationOf(Jwt token) {
    TokenOrganization organization = TokenOrganization.from(token);
    List<GrantedAuthority> authorities = authoritiesIn(organization);

    return new JwtAuthenticationToken(token, authorities);
  }

  private List<GrantedAuthority> authoritiesIn(TokenOrganization organization) {
    List<GrantedAuthority> authorities = new ArrayList<>();

    for (Object role : rolesAt(apiRolesClaimPath, organization)) {
      if (role instanceof String roleName && !RoleNames.ADMINISTRATOR.equals(roleName)) {
        authorities.add(new SimpleGrantedAuthority(roleName));
      }
    }

    if (rolesAt(REALM_ROLES_CLAIM_PATH, organization).contains(RoleNames.ADMINISTRATOR)) {
      authorities.add(new SimpleGrantedAuthority(RoleNames.ADMINISTRATOR));
    }

    return List.copyOf(authorities);
  }

  private static List<?> rolesAt(List<String> claimPath, TokenOrganization organization) {
    Object claimAtPath = organization.entry();

    for (String claimName : claimPath) {
      if (!(claimAtPath instanceof Map<?, ?> enclosingClaim)) {
        return List.of();
      }

      claimAtPath = enclosingClaim.get(claimName);
    }

    if (!(claimAtPath instanceof List<?> roles)) {
      return List.of();
    }

    return roles;
  }
}

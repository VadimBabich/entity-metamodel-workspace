package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.config.RoleNames;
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

// The administrator's role is a role of the realm and the API's own roles are roles of its client. Each is read
// only from its own claim, so a role of the same name given in the other place opens nothing.
@Component
class TokenRolesConverter implements Converter<Jwt, Mono<AbstractAuthenticationToken>> {

  private static final List<String> REALM_ROLES_CLAIM_PATH = List.of("realm_access", "roles");

  private final List<String> rolesClaimPath;

  TokenRolesConverter(TokenProperties tokens) {
    this.rolesClaimPath = tokens.rolesClaimPath();
  }

  @Override
  public Mono<AbstractAuthenticationToken> convert(Jwt token) {
    List<GrantedAuthority> authorities = authoritiesOf(token);

    return Mono.just(new JwtAuthenticationToken(token, authorities));
  }

  private List<GrantedAuthority> authoritiesOf(Jwt token) {
    List<GrantedAuthority> authorities = new ArrayList<>();

    for (Object role : rolesAt(rolesClaimPath, token)) {
      if (role instanceof String roleName && !RoleNames.ADMINISTRATOR.equals(roleName)) {
        authorities.add(new SimpleGrantedAuthority(roleName));
      }
    }

    if (rolesAt(REALM_ROLES_CLAIM_PATH, token).contains(RoleNames.ADMINISTRATOR)) {
      authorities.add(new SimpleGrantedAuthority(RoleNames.ADMINISTRATOR));
    }

    return List.copyOf(authorities);
  }

  private static List<?> rolesAt(List<String> claimPath, Jwt token) {
    Object claimAtPath = token.getClaims();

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

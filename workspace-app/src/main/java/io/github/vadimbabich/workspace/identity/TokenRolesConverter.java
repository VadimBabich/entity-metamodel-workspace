package io.github.vadimbabich.workspace.identity;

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

@Component
class TokenRolesConverter implements Converter<Jwt, Mono<AbstractAuthenticationToken>> {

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

    for (Object role : rolesOf(token)) {
      if (role instanceof String roleName) {
        authorities.add(new SimpleGrantedAuthority(roleName));
      }
    }

    return List.copyOf(authorities);
  }

  private List<?> rolesOf(Jwt token) {
    Object claimAtPath = token.getClaims();

    for (String claimName : rolesClaimPath) {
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

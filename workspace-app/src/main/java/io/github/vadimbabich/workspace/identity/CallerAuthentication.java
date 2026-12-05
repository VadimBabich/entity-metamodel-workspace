package io.github.vadimbabich.workspace.identity;

import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import reactor.core.publisher.Mono;

class CallerAuthentication extends AbstractAuthenticationToken {

  private final Caller caller;
  private final Jwt token;

  CallerAuthentication(Caller caller, JwtAuthenticationToken tokenAuthentication) {
    super(tokenAuthentication.getAuthorities());
    this.caller = caller;
    this.token = tokenAuthentication.getToken();
    setAuthenticated(true);
  }

  static Mono<CallerAuthentication> current() {
    return ReactiveSecurityContextHolder.getContext()
        .flatMap(CallerAuthentication::resolvedIn);
  }

  @Override
  public Caller getPrincipal() {
    return caller;
  }

  @Override
  public Jwt getCredentials() {
    return token;
  }

  @Override
  public String getName() {
    return caller.sub();
  }

  // The inherited equals accepts any authentication token with the same principal and credentials; a caller's
  // authentication equals only another caller's. hashCode is overridden with it and keeps the inherited hash.
  @Override
  public boolean equals(@Nullable Object other) {
    if (!(other instanceof CallerAuthentication)) {
      return false;
    }

    return super.equals(other);
  }

  @Override
  public int hashCode() {
    return super.hashCode();
  }

  private static Mono<CallerAuthentication> resolvedIn(SecurityContext securityContext) {
    if (securityContext.getAuthentication() instanceof CallerAuthentication callerAuthentication) {
      return Mono.just(callerAuthentication);
    }

    return Mono.empty();
  }
}

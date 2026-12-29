package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.web.error.RefusedValidTokenException;
import java.util.Optional;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

// Keeps the default, lowest order, to run after the security chain: a caller the chain refuses must get no user row.
@Component
class CallerFilter implements WebFilter {

  private static final String PATH_SEPARATOR = "/";

  private final CallerResolver callers;
  private final ServerAuthenticationEntryPoint authenticationEntryPoint;
  private final String managementPathPrefix;

  CallerFilter(
      CallerResolver callers,
      ServerAuthenticationEntryPoint authenticationEntryPoint,
      WebEndpointProperties webEndpoints) {
    this.callers = callers;
    this.authenticationEntryPoint = authenticationEntryPoint;
    this.managementPathPrefix = webEndpoints.getBasePath() + PATH_SEPARATOR;
  }

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    if (isManagementRequest(exchange)) {
      return chain.filter(exchange);
    }

    // Not switchIfEmpty: the chain's Mono<Void> is always empty, so the fallback would run it again.
    return exchange.getPrincipal()
        .ofType(JwtAuthenticationToken.class)
        .singleOptional()
        .flatMap(tokenAuthentication -> continueWithCallerIfAuthenticated(tokenAuthentication, exchange, chain));
  }

  private boolean isManagementRequest(ServerWebExchange exchange) {
    String requestPath = exchange.getRequest().getPath().value();

    return requestPath.startsWith(managementPathPrefix);
  }

  private Mono<Void> continueWithCallerIfAuthenticated(
      Optional<JwtAuthenticationToken> tokenAuthentication, ServerWebExchange exchange, WebFilterChain chain) {
    if (tokenAuthentication.isEmpty()) {
      return chain.filter(exchange);
    }

    return continueAsResolvedCaller(tokenAuthentication.get(), exchange, chain);
  }

  private Mono<Void> continueAsResolvedCaller(
      JwtAuthenticationToken tokenAuthentication, ServerWebExchange exchange, WebFilterChain chain) {
    return callers.resolve(tokenAuthentication.getToken())
        .flatMap(caller -> continueAs(caller, tokenAuthentication, exchange, chain))
        .onErrorResume(CallerRefusedException.class, refusal -> refuse(exchange, refusal, tokenAuthentication.getToken()));
  }

  private static Mono<Void> continueAs(
      Caller caller, JwtAuthenticationToken tokenAuthentication, ServerWebExchange exchange, WebFilterChain chain) {
    CallerAuthentication callerAuthentication = new CallerAuthentication(caller, tokenAuthentication);

    return chain.filter(exchange)
        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(callerAuthentication));
  }

  private Mono<Void> refuse(ServerWebExchange exchange, CallerRefusedException refusal, Jwt token) {
    RefusedValidTokenException refusedToken = new RefusedValidTokenException(refusal.getMessage(), token.getSubject());

    return authenticationEntryPoint.commence(exchange, refusedToken);
  }
}

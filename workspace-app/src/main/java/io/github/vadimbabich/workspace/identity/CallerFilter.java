package io.github.vadimbabich.workspace.identity;

import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.BearerTokenErrorCodes;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

// Must keep the default, lowest order, after the security chain: it needs the validated token, and must not write a
// user row for a caller the chain refuses.
@Component
class CallerFilter implements WebFilter {

  private static final Logger LOG = LoggerFactory.getLogger(CallerFilter.class);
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

    // Not switchIfEmpty: the chain's Mono<Void> completes empty, so the fallback would run the chain again.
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
        .onErrorResume(CallerRefusedException.class, refusal -> refuse(exchange, refusal));
  }

  private static Mono<Void> continueAs(
      Caller caller, JwtAuthenticationToken tokenAuthentication, ServerWebExchange exchange, WebFilterChain chain) {
    CallerAuthentication callerAuthentication = new CallerAuthentication(caller, tokenAuthentication);

    return chain.filter(exchange)
        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(callerAuthentication));
  }

  private Mono<Void> refuse(ServerWebExchange exchange, CallerRefusedException refusal) {
    LOG.atInfo()
        .addKeyValue("http.request.id", exchange.getRequest().getId())
        .addKeyValue("event.reason", refusal::getMessage)
        .log("A valid token was refused");

    BearerTokenError invalidToken = new BearerTokenError(
        BearerTokenErrorCodes.INVALID_TOKEN, HttpStatus.UNAUTHORIZED, refusal.getMessage(), null);

    return authenticationEntryPoint.commence(exchange, new OAuth2AuthenticationException(invalidToken));
  }
}

package io.github.vadimbabich.workspace.web.error;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
class ProblemAuthenticationEntryPoint implements ServerAuthenticationEntryPoint {

  private static final String BEARER = "Bearer";
  private static final String EXPIRED = "expired";
  private static final String CLAIMS = "claims";
  private static final String INVALID = "invalid";
  private static final String EXPIRED_TOKEN_MESSAGE_PREFIX = "Jwt expired";
  private static final String INVALID_CLAIM_MESSAGE_PART = "claim is not valid";

  private final ProblemDetails problems;
  private final ProblemResponseWriter problemWriter;
  private final SecurityEventLog securityEvents;

  ProblemAuthenticationEntryPoint(
      ProblemDetails problems, ProblemResponseWriter problemWriter, SecurityEventLog securityEvents) {
    this.problems = problems;
    this.problemWriter = problemWriter;
    this.securityEvents = securityEvents;
  }

  @Override
  public Mono<Void> commence(ServerWebExchange exchange, AuthenticationException refusal) {
    ProblemDetail problem = problems.of(ProblemCondition.UNAUTHENTICATED, exchange);
    String challenge = challengeFor(refusal);

    exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, challenge);

    return refusalEvent(exchange, refusal)
        .then(problemWriter.write(problem, exchange));
  }

  // Only the application's own reason is logged as is: other messages may quote the client's input.
  private Mono<Void> refusalEvent(ServerWebExchange exchange, AuthenticationException refusal) {
    if (refusal instanceof RefusedValidTokenException refusedValidToken) {
      return securityEvents.refusedValidToken(
          exchange, refusedValidToken.applicationReason(), refusedValidToken.tokenSubject());
    }

    if (refusal instanceof InvalidBearerTokenException undecodableToken) {
      return securityEvents.refusedToken(exchange, reasonForUndecodableToken(undecodableToken));
    }

    if (refusal instanceof OAuth2AuthenticationException) {
      return securityEvents.refusedToken(exchange, INVALID);
    }

    return securityEvents.refusedForNoToken(exchange);
  }

  private static String reasonForUndecodableToken(InvalidBearerTokenException undecodableToken) {
    String decoderMessage = undecodableToken.getMessage();

    if (decoderMessage == null) {
      return INVALID;
    }

    if (decoderMessage.startsWith(EXPIRED_TOKEN_MESSAGE_PREFIX)) {
      return EXPIRED;
    }

    if (decoderMessage.contains(INVALID_CLAIM_MESSAGE_PART)) {
      return CLAIMS;
    }

    return INVALID;
  }

  private static String challengeFor(AuthenticationException refusal) {
    if (refusal instanceof OAuth2AuthenticationException tokenRefusal) {
      return BEARER + " error=\"" + tokenRefusal.getError().getErrorCode() + "\"";
    }

    return BEARER;
  }
}

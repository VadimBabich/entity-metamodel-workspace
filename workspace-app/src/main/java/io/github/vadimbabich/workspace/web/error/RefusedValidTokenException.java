package io.github.vadimbabich.workspace.web.error;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.BearerTokenErrorCodes;

/**
 * A valid token the application refuses, for a reason that is safe to log. The subject names the user while the
 * exchange has no principal.
 */
public final class RefusedValidTokenException extends OAuth2AuthenticationException {

  private final String applicationReason;
  private final @Nullable String tokenSubject;

  public RefusedValidTokenException(String applicationReason, @Nullable String tokenSubject) {
    super(invalidTokenError(applicationReason));
    this.applicationReason = applicationReason;
    this.tokenSubject = tokenSubject;
  }

  String applicationReason() {
    return applicationReason;
  }

  @Nullable String tokenSubject() {
    return tokenSubject;
  }

  private static BearerTokenError invalidTokenError(String applicationReason) {
    return new BearerTokenError(BearerTokenErrorCodes.INVALID_TOKEN, HttpStatus.UNAUTHORIZED, applicationReason, null);
  }
}

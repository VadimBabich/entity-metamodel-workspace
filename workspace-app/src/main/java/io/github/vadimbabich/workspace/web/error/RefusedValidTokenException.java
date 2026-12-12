package io.github.vadimbabich.workspace.web.error;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.BearerTokenErrorCodes;

/**
 * A token the resource server accepted but the application refuses. Its reason is the application's own wording, so
 * it is logged as written.
 */
public final class RefusedValidTokenException extends OAuth2AuthenticationException {

  private final String applicationReason;

  public RefusedValidTokenException(String applicationReason) {
    super(invalidTokenError(applicationReason));
    this.applicationReason = applicationReason;
  }

  String applicationReason() {
    return applicationReason;
  }

  private static BearerTokenError invalidTokenError(String applicationReason) {
    return new BearerTokenError(BearerTokenErrorCodes.INVALID_TOKEN, HttpStatus.UNAUTHORIZED, applicationReason, null);
  }
}

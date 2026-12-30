package io.github.vadimbabich.workspace.identity;

import java.security.Principal;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

/** Who a valid token says its holder is. Neither the organization nor the subject has been looked up. */
public record TokenHolder(String companyAlias, String subject) {

  /** Empty without a token, and for one without a subject or without exactly one organization. */
  public static Optional<TokenHolder> of(Principal principal) {
    if (principal instanceof Authentication authentication && authentication.getCredentials() instanceof Jwt token) {
      return namedBy(token);
    }

    return Optional.empty();
  }

  private static Optional<TokenHolder> namedBy(Jwt token) {
    try {
      String subject = TokenIdentity.subjectOf(token);
      String companyAlias = TokenOrganization.from(token).alias();

      return Optional.of(new TokenHolder(companyAlias, subject));
    } catch (CallerRefusedException _) {
      return Optional.empty();
    }
  }
}

package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
class TokenDecoder implements ReactiveJwtDecoder {

  private static final String AUTHORIZED_PARTY = "azp";

  private final NimbusReactiveJwtDecoder signatureCheckingDecoder;

  TokenDecoder(
      SigningKeys signingKeys,
      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
      @Value("${spring.security.oauth2.resourceserver.jwt.audiences}") List<String> audiences,
      TokenProperties tokens) {
    OAuth2TokenValidator<Jwt> issuerAudienceAndParty = JwtValidators.createDefaultWithValidators(
        List.of(new JwtIssuerValidator(issuer), audienceValidator(audiences), authorizedPartyValidator(tokens)));

    this.signatureCheckingDecoder = NimbusReactiveJwtDecoder.withJwkSource(signingKeys::keysFor)
        .jwsAlgorithm(SignatureAlgorithm.RS256)
        .build();
    this.signatureCheckingDecoder.setJwtValidator(issuerAudienceAndParty);
  }

  @Override
  public Mono<Jwt> decode(String token) {
    return signatureCheckingDecoder.decode(token)
        .onErrorMap(TokenDecoder::answerableFailure);
  }

  private static OAuth2TokenValidator<Jwt> audienceValidator(List<String> audiences) {
    return new JwtClaimValidator<Collection<String>>(
        JwtClaimNames.AUD, tokenAudiences -> namesAny(tokenAudiences, audiences));
  }

  // Other clients of the realm can obtain tokens with this API's audience and roles; only the named ones may call it.
  private static OAuth2TokenValidator<Jwt> authorizedPartyValidator(TokenProperties tokens) {
    List<String> authorizedParties = List.copyOf(tokens.authorizedParties());

    return new JwtClaimValidator<String>(AUTHORIZED_PARTY, authorizedParties::contains);
  }

  private static boolean namesAny(Collection<String> tokenAudiences, List<String> audiences) {
    return !Collections.disjoint(tokenAudiences, audiences);
  }

  // A token whose keys cannot be fetched is not a bad token: it is answered 503 with a time to retry, not 401.
  private static Throwable answerableFailure(Throwable decodingFailure) {
    Optional<SigningKeysUnavailableException> unavailableKeys = unavailableKeysIn(decodingFailure);

    if (unavailableKeys.isEmpty()) {
      return decodingFailure;
    }

    return identityProviderUnavailable(unavailableKeys.get());
  }

  private static Optional<SigningKeysUnavailableException> unavailableKeysIn(Throwable decodingFailure) {
    Throwable cause = decodingFailure;

    while (cause != null) {
      if (cause instanceof SigningKeysUnavailableException unavailableKeys) {
        return Optional.of(unavailableKeys);
      }

      cause = cause.getCause();
    }

    return Optional.empty();
  }

  private static ProblemConditionException identityProviderUnavailable(SigningKeysUnavailableException unavailableKeys) {
    String retryAfterSeconds = String.valueOf(unavailableKeys.retryAfter().toSeconds());
    ProblemConditionException unavailable =
        new ProblemConditionException(ProblemCondition.IDENTITY_PROVIDER_UNAVAILABLE);

    unavailable.getHeaders().set(HttpHeaders.RETRY_AFTER, retryAfterSeconds);

    return unavailable;
  }
}

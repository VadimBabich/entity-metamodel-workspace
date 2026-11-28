package io.github.vadimbabich.workspace.identity;

import static io.github.vadimbabich.workspace.support.TestTokens.AUDIENCE;
import static io.github.vadimbabich.workspace.support.TestTokens.NAMED_CLIENT;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

class TokenDecoderTest {

  private static final String ISSUER = "https://issuer.example";

  private final RSAKey signingKey = newKey();
  private final TokenDecoder decoder =
      new TokenDecoder(_ -> Flux.just(signingKey.toPublicJWK()), ISSUER, List.of(AUDIENCE, "reporting-api"),
          new TokenProperties(AUDIENCE, List.of(NAMED_CLIENT, "workspace-dev-cli"), null));

  @Test
  void aTokenForAnyConfiguredAudienceIsAccepted() {
    StepVerifier.create(decoder.decode(tokenFor("reporting-api", NAMED_CLIENT)))
        .expectNextMatches(jwt -> Objects.requireNonNull(jwt.getAudience()).contains("reporting-api"))
        .verifyComplete();
  }

  @Test
  void aTokenForAnotherAudienceIsRefused() {
    StepVerifier.create(decoder.decode(tokenFor("account", NAMED_CLIENT)))
        .expectError()
        .verify();
  }

  @Test
  void aTokenWithoutAnAudienceIsRefusedAsInvalid() {
    StepVerifier.create(decoder.decode(tokenFor(null, NAMED_CLIENT)))
        .expectError(JwtValidationException.class)
        .verify();
  }

  @Test
  void aTokenIssuedToANamedClientIsAccepted() {
    StepVerifier.create(decoder.decode(tokenFor("workspace-api", "workspace-dev-cli")))
        .expectNextMatches(jwt -> "workspace-dev-cli".equals(jwt.getClaimAsString("azp")))
        .verifyComplete();
  }

  @Test
  void aTokenIssuedToAnotherClientOfTheRealmIsRefused() {
    StepVerifier.create(decoder.decode(tokenFor("workspace-api", "other-app")))
        .expectError(JwtValidationException.class)
        .verify();
  }

  @Test
  void aTokenNamingNoAuthorizedPartyIsRefused() {
    StepVerifier.create(decoder.decode(tokenFor("workspace-api", null)))
        .expectError(JwtValidationException.class)
        .verify();
  }

  @Test
  void aTokenSignedWithHmacUsingThePublicKeyAsSecretIsRefused() throws JOSEException {
    byte[] publicKeyAsSecret = signingKey.toRSAPublicKey().getEncoded();
    SignedJWT confusedToken = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("test").build(),
        claimsFor(AUDIENCE, NAMED_CLIENT));

    confusedToken.sign(new MACSigner(publicKeyAsSecret));

    StepVerifier.create(decoder.decode(confusedToken.serialize()))
        .expectError(JwtException.class)
        .verify();
  }

  @Test
  void anUnsignedTokenIsRefused() {
    String unsignedToken = new PlainJWT(claimsFor(AUDIENCE, NAMED_CLIENT)).serialize();

    StepVerifier.create(decoder.decode(unsignedToken))
        .expectError(JwtException.class)
        .verify();
  }

  private String tokenFor(@Nullable String audience, @Nullable String authorizedParty) {
    SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(),
        claimsFor(audience, authorizedParty));

    try {
      token.sign(new RSASSASigner(signingKey));
    } catch (JOSEException signingFailure) {
      throw new IllegalStateException("could not sign a test token", signingFailure);
    }

    return token.serialize();
  }

  private static JWTClaimsSet claimsFor(@Nullable String audience, @Nullable String authorizedParty) {
    return new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .audience(audience)
        .claim("azp", authorizedParty)
        .subject("sub-alice")
        .issueTime(new Date())
        .expirationTime(Date.from(Instant.now().plusSeconds(60)))
        .build();
  }

  private static RSAKey newKey() {
    try {
      return new RSAKeyGenerator(2048).keyID("test").generate();
    } catch (JOSEException generationFailure) {
      throw new IllegalStateException("could not generate a test key", generationFailure);
    }
  }
}

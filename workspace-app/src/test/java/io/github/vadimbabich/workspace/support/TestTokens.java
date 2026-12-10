package io.github.vadimbabich.workspace.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.vadimbabich.workspace.identity.SigningKeys;
import io.github.vadimbabich.workspace.identity.SigningKeysUnavailableException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Flux;

/**
 * Signed tokens for tests of the token itself, and the keys the decoder trusts in tests, including a key id whose keys
 * cannot be obtained. Every other test authenticates with Spring Security's {@code mockJwt()}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestTokens {

  public static final String ISSUER = "http://localhost:8180/realms/workspace";
  public static final String AUDIENCE = "workspace-api";
  public static final String NAMED_CLIENT = "workspace-ui";

  public static final String UNAVAILABLE_KEY_ID = "keys-unavailable";

  private static final String TRUSTED_KEY_ID = "test-key";
  private static final KeyPair SIGNING_KEYS = newRsaKeyPair();
  private static final JWK TRUSTED_PUBLIC_KEY = new RSAKey.Builder((RSAPublicKey) SIGNING_KEYS.getPublic())
      .keyID(TRUSTED_KEY_ID)
      .build();

  @Bean
  @Primary
  SigningKeys trustingTheTestKey() {
    return TestTokens::keysFor;
  }

  private static Flux<JWK> keysFor(SignedJWT token) {
    String keyId = token.getHeader().getKeyID();

    if (UNAVAILABLE_KEY_ID.equals(keyId)) {
      IllegalStateException unreachable = new IllegalStateException("the test identity provider is unreachable");

      Duration retryAfter = Duration.ofSeconds(10);

      return Flux.error(new SigningKeysUnavailableException("the test keys are unavailable", retryAfter, unreachable));
    }

    if (TRUSTED_KEY_ID.equals(keyId)) {
      return Flux.just(TRUSTED_PUBLIC_KEY);
    }

    return Flux.empty();
  }

  public static String signedToken(String subject, Instant expiresAt) {
    return signedToken(trustedSigningKey(), ISSUER, AUDIENCE, subject, expiresAt);
  }

  public static String signedToken(
      PrivateKey signingKey, String issuer, String audience, String subject, Instant expiresAt) {
    return signedToken(TRUSTED_KEY_ID, signingKey, issuer, audience, subject, expiresAt, Grants.EVERY_ROLE, Map.of());
  }

  public static String signedTokenNamingAnUnavailableKey(String subject) {
    return signedToken(
        UNAVAILABLE_KEY_ID, trustedSigningKey(), ISSUER, AUDIENCE, subject, inAMinute(), Grants.EVERY_ROLE, Map.of());
  }

  public static String signedTokenIssuedTo(String authorizedParty, String subject) {
    Grants grants = new Grants(authorizedParty, TestCallers.API_ROLES, List.of());

    return signedToken(TRUSTED_KEY_ID, trustedSigningKey(), ISSUER, AUDIENCE, subject, inAMinute(), grants, Map.of());
  }

  public static String signedTokenWithRoles(List<String> apiRoles, List<String> realmRoles, String subject) {
    Grants grants = new Grants(NAMED_CLIENT, apiRoles, realmRoles);

    return signedToken(TRUSTED_KEY_ID, trustedSigningKey(), ISSUER, AUDIENCE, subject, inAMinute(), grants, Map.of());
  }

  public static String signedTokenWithEmail(String subject, String email) {
    return signedToken(
        TRUSTED_KEY_ID, trustedSigningKey(), ISSUER, AUDIENCE, subject, inAMinute(), Grants.EVERY_ROLE,
        Map.of("email", email, "email_verified", true));
  }

  private static Instant inAMinute() {
    return Instant.now().plusSeconds(60);
  }

  private static String signedToken(
      String keyId,
      PrivateKey signingKey,
      String issuer,
      String audience,
      String subject,
      Instant expiresAt,
      Grants grants,
      Map<String, Object> profileClaims) {
    JWTClaimsSet.Builder claimsBuilder = new JWTClaimsSet.Builder()
        .issuer(issuer)
        .audience(audience)
        .subject(subject)
        .claim("azp", grants.authorizedParty())
        .claim("organization", List.of(TestCallers.ACME))
        .claim("resource_access", Map.of(AUDIENCE, Map.of("roles", grants.apiRoles())))
        .claim("realm_access", Map.of("roles", grants.realmRoles()))
        .issueTime(Date.from(expiresAt.minusSeconds(300)))
        .expirationTime(Date.from(expiresAt));

    for (Map.Entry<String, Object> profileClaim : profileClaims.entrySet()) {
      claimsBuilder.claim(profileClaim.getKey(), profileClaim.getValue());
    }

    JWTClaimsSet claims = claimsBuilder.build();

    SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(), claims);

    try {
      token.sign(new RSASSASigner(signingKey));
    } catch (JOSEException signingFailure) {
      throw new IllegalStateException("could not sign a test token", signingFailure);
    }

    return token.serialize();
  }

  public static PrivateKey trustedSigningKey() {
    return SIGNING_KEYS.getPrivate();
  }

  public static KeyPair newRsaKeyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (NoSuchAlgorithmException missingAlgorithm) {
      throw new IllegalStateException("the JDK offers no RSA key generator", missingAlgorithm);
    }
  }

  private record Grants(String authorizedParty, List<String> apiRoles, List<String> realmRoles) {

    static final Grants EVERY_ROLE = new Grants(NAMED_CLIENT, TestCallers.API_ROLES, List.of());
  }
}

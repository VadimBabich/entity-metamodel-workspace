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
 * Signed tokens and the keys behind them, for tests of the token itself. Every other test uses {@code mockJwt()}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestTokens {

  public static final String ISSUER = "http://localhost:8180/realms/workspace";
  public static final String AUDIENCE = "workspace-api";
  public static final String NAMED_CLIENT = "workspace-ui";

  public static final String UNAVAILABLE_KEY_ID = "keys-unavailable";

  private static final String TRUSTED_KEY_ID = "test-key";
  private static final String ORGANIZATION = "organization";
  private static final Map<String, Object> EVERY_API_ROLE_IN_ACME =
      Map.of(ORGANIZATION, Map.of(TestCallers.ACME, rolesClaims(TestCallers.API_ROLES, List.of())));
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
    JWTClaimsSet claims = claimsFor(NAMED_CLIENT, subject, expiresAt, EVERY_API_ROLE_IN_ACME)
        .issuer(issuer)
        .audience(audience)
        .build();

    return signed(TRUSTED_KEY_ID, signingKey, claims);
  }

  public static String signedTokenNamingAnUnavailableKey(String subject) {
    JWTClaimsSet claims = claimsFor(NAMED_CLIENT, subject, inAMinute(), EVERY_API_ROLE_IN_ACME).build();

    return signed(UNAVAILABLE_KEY_ID, trustedSigningKey(), claims);
  }

  public static String signedTokenIssuedTo(String authorizedParty, String subject) {
    JWTClaimsSet claims = claimsFor(authorizedParty, subject, inAMinute(), EVERY_API_ROLE_IN_ACME).build();

    return signed(TRUSTED_KEY_ID, trustedSigningKey(), claims);
  }

  public static String signedTokenWithRoles(List<String> apiRoles, List<String> realmRoles, String subject) {
    Map<String, Object> rolesInAcme = Map.of(ORGANIZATION, Map.of(TestCallers.ACME, rolesClaims(apiRoles, realmRoles)));

    return signedTokenWithClaims(rolesInAcme, subject);
  }

  public static String signedTokenWithEmail(String subject, String email) {
    JWTClaimsSet claims = claimsFor(NAMED_CLIENT, subject, inAMinute(), EVERY_API_ROLE_IN_ACME)
        .claim("email", email)
        .claim("email_verified", true)
        .build();

    return signed(TRUSTED_KEY_ID, trustedSigningKey(), claims);
  }

  public static String signedTokenWithClaims(Map<String, Object> organizationAndRoles, String subject) {
    JWTClaimsSet claims = claimsFor(NAMED_CLIENT, subject, inAMinute(), organizationAndRoles).build();

    return signed(TRUSTED_KEY_ID, trustedSigningKey(), claims);
  }

  public static Map<String, Object> rolesClaims(List<String> apiRoles, List<String> realmRoles) {
    return Map.of(
        "resource_access", Map.of(AUDIENCE, Map.of("roles", apiRoles)),
        "realm_access", Map.of("roles", realmRoles));
  }

  private static Instant inAMinute() {
    return Instant.now().plusSeconds(60);
  }

  private static JWTClaimsSet.Builder claimsFor(
      String authorizedParty, String subject, Instant expiresAt, Map<String, Object> organizationAndRoles) {
    JWTClaimsSet.Builder claimsBuilder = new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .audience(AUDIENCE)
        .subject(subject)
        .claim("azp", authorizedParty)
        .issueTime(Date.from(expiresAt.minusSeconds(300)))
        .expirationTime(Date.from(expiresAt));

    for (Map.Entry<String, Object> claim : organizationAndRoles.entrySet()) {
      claimsBuilder.claim(claim.getKey(), claim.getValue());
    }

    return claimsBuilder;
  }

  private static String signed(String keyId, PrivateKey signingKey, JWTClaimsSet claims) {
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
}

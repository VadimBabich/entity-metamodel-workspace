package io.github.vadimbabich.workspace.identity;

import static io.github.vadimbabich.workspace.support.TestTokens.AUDIENCE;
import static io.github.vadimbabich.workspace.support.TestTokens.NAMED_CLIENT;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.test.StepVerifier;

class TokenRolesConverterTest {

  private final TokenRolesConverter converter =
      new TokenRolesConverter(new TokenProperties(AUDIENCE, List.of(NAMED_CLIENT), null));

  @Test
  void eachRoleOfTheApiClientBecomesOneAuthority() {
    Jwt token = tokenWithResourceAccess(Map.of(AUDIENCE, Map.of("roles", List.of("list", "read"))));

    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .containsExactlyInAnyOrder("list", "read"))
        .verifyComplete();
  }

  @Test
  void theAuthenticationIsNamedByTheTokensSubject() {
    Jwt token = tokenWithResourceAccess(Map.of(AUDIENCE, Map.of("roles", List.of("list"))));

    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getName()).isEqualTo("sub-alice"))
        .verifyComplete();
  }

  @Test
  void rolesOfAnotherClientGiveNoAuthority() {
    Jwt token = tokenWithResourceAccess(Map.of("account", Map.of("roles", List.of("list", "manage-account"))));

    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities()).isEmpty())
        .verifyComplete();
  }

  @Test
  void aRoleTheApiDoesNotDefineBecomesAnAuthorityThatNoOperationRequires() {
    Jwt token = tokenWithResourceAccess(Map.of(AUDIENCE, Map.of("roles", List.of("list", "uma_protection"))));

    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .containsExactly("list", "uma_protection"))
        .verifyComplete();
  }

  @Test
  void aMalformedResourceAccessClaimGivesNoAuthorityAndNoError() {
    List<Object> malformedClaims = List.of(
        "workspace-api",
        Map.of(AUDIENCE, "list"),
        Map.of(AUDIENCE, Map.of("roles", "list")),
        Map.of(AUDIENCE, Map.of("roles", List.of(1, Map.of("name", "list")))));

    for (Object malformedClaim : malformedClaims) {
      Jwt token = tokenWithResourceAccess(malformedClaim);

      StepVerifier.create(converter.convert(token))
          .assertNext(authentication -> assertThat(authentication.getAuthorities()).as("%s", malformedClaim).isEmpty())
          .verifyComplete();
    }
  }

  @Test
  void rolesAreReadFromTheConfiguredClaimPath() {
    List<String> topLevelRoles = List.of("roles");
    TokenRolesConverter topLevelConverter =
        new TokenRolesConverter(new TokenProperties(AUDIENCE, List.of(NAMED_CLIENT), topLevelRoles));
    Jwt token = tokenBuilder().claim("roles", List.of("list", "read")).build();

    StepVerifier.create(topLevelConverter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .containsExactlyInAnyOrder("list", "read"))
        .verifyComplete();
  }

  @Test
  void aClaimNamedByAUrlIsOneSegmentOfThePath() {
    String namespacedClaim = "https://workspace.example/roles";
    TokenRolesConverter namespacedConverter =
        new TokenRolesConverter(new TokenProperties(AUDIENCE, List.of(NAMED_CLIENT), List.of(namespacedClaim)));
    Jwt token = tokenBuilder().claim(namespacedClaim, List.of("list")).build();

    StepVerifier.create(namespacedConverter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities())
            .extracting(GrantedAuthority::getAuthority)
            .containsExactly("list"))
        .verifyComplete();
  }

  @Test
  void withoutAConfiguredPathRolesAreReadWhereKeycloakPutsTheApiClientsRoles() {
    TokenProperties defaults = new TokenProperties(AUDIENCE, List.of(NAMED_CLIENT), null);

    assertThat(defaults.rolesClaimPath()).containsExactly("resource_access", AUDIENCE, "roles");
  }

  @Test
  void aTokenWithoutResourceAccessGivesNoAuthority() {
    Jwt token = tokenBuilder().build();

    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities()).isEmpty())
        .verifyComplete();
  }

  private static Jwt tokenWithResourceAccess(Object resourceAccess) {
    return tokenBuilder()
        .claim("resource_access", resourceAccess)
        .build();
  }

  private static Jwt.Builder tokenBuilder() {
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject("sub-alice");
  }
}

package io.github.vadimbabich.workspace.identity;

import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.API_ROLES;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.organizationClaimFor;
import static io.github.vadimbabich.workspace.support.TestTokens.AUDIENCE;
import static io.github.vadimbabich.workspace.support.TestTokens.NAMED_CLIENT;
import static io.github.vadimbabich.workspace.support.TestTokens.rolesClaims;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.web.error.RefusedValidTokenException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.test.StepVerifier;

class TokenRolesConverterTest {

  private final TokenRolesConverter converter =
      new TokenRolesConverter(new TokenProperties(AUDIENCE, List.of(NAMED_CLIENT)));

  @Test
  void bothKindsOfRoleInTheCompanysEntryBecomeAuthorities() {
    Map<String, Object> entry = rolesClaims(List.of("list", "read"), List.of("offline_access", "company-admin"));

    expectAuthorities(tokenOfAcme(entry), "list", "read", "company-admin");
  }

  @Test
  @DisplayName("the same roles at the token's top level give no authority: they say nothing about the company")
  void rolesAtTheTopLevelGiveNoAuthority() {
    Jwt token = tokenBuilder()
        .claims(claims -> claims.putAll(rolesClaims(API_ROLES, List.of("company-admin"))))
        .claim("organization", organizationClaimFor(ACME))
        .build();

    expectAuthorities(token);
  }

  @Test
  void theAuthenticationIsNamedByTheTokensSubject() {
    Jwt token = tokenOfAcme(rolesClaims(List.of("list"), List.of()));

    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getName()).isEqualTo("sub-alice"))
        .verifyComplete();
  }

  @Test
  void rolesOfAnotherClientGiveNoAuthority() {
    expectAuthorities(tokenOfAcmeWithResourceAccess(
        Map.of("account", Map.of("roles", List.of("list", "manage-account")))));
  }

  @Test
  void aRoleTheApiDoesNotDefineBecomesAnAuthorityThatNoOperationRequires() {
    expectAuthorities(tokenOfAcme(rolesClaims(List.of("list", "uma_protection"), List.of())), "list", "uma_protection");
  }

  @Test
  void aRealmRoleNamedAsAnApiRoleGivesNoAuthority() {
    expectAuthorities(tokenOfAcme(rolesClaims(List.of(), List.of("assign", "list"))));
  }

  @Test
  void aRoleOfTheApiClientNamedAsTheAdministratorGivesNoAuthority() {
    expectAuthorities(tokenOfAcme(rolesClaims(List.of("list", "company-admin"), List.of())), "list");
  }

  @Test
  void anEntryWithoutRolesOrThatIsNoObjectGivesNoAuthorityAndNoError() {
    List<Object> entries = List.of(Map.of(), "list", List.of("list"));

    for (Object entry : entries) {
      expectAuthorities(tokenOfAcme(entry));
    }
  }

  @Test
  void aMalformedResourceAccessClaimGivesNoAuthorityAndNoError() {
    List<Object> malformedClaims = List.of(
        "workspace-api",
        Map.of(AUDIENCE, "list"),
        Map.of(AUDIENCE, Map.of("roles", "list")),
        Map.of(AUDIENCE, Map.of("roles", List.of(1, Map.of("name", "list")))));

    for (Object malformedClaim : malformedClaims) {
      expectAuthorities(tokenOfAcmeWithResourceAccess(malformedClaim));
    }
  }

  @Test
  void aMalformedRealmAccessClaimGivesNoAuthorityAndNoError() {
    List<Object> malformedClaims = List.of(
        "company-admin",
        List.of("company-admin"),
        Map.of("roles", "company-admin"),
        Map.of("roles", List.of(Map.of("name", "company-admin"))));

    for (Object malformedClaim : malformedClaims) {
      expectAuthorities(tokenOfAcme(Map.of("realm_access", malformedClaim)));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("claimsWithoutExactlyOneCompany")
  @DisplayName("a token without exactly one company is refused before its roles are read, and the refusal names its user")
  void aTokenWithoutExactlyOneCompanyIsRefused(String shape, Map<String, Object> companyClaims, String reason) {
    Jwt token = tokenBuilder()
        .claims(claims -> claims.putAll(rolesClaims(API_ROLES, List.of("company-admin"))))
        .claims(claims -> claims.putAll(companyClaims))
        .build();

    StepVerifier.create(converter.convert(token))
        .expectErrorSatisfies(refusal -> assertThat(refusal)
            .as(shape)
            .isInstanceOf(RefusedValidTokenException.class)
            .hasMessage(reason)
            .hasFieldOrPropertyWithValue("tokenSubject", "sub-alice"))
        .verify();
  }

  private static List<Arguments> claimsWithoutExactlyOneCompany() {
    Map<String, Object> everyRole = rolesClaims(API_ROLES, List.of("company-admin"));
    Map<String, Object> twoCompanies = Map.of(ACME, everyRole, GLOBEX, everyRole);

    return List.of(
        Arguments.of("no claim", Map.of(), "the token names no organization"),
        Arguments.of("a list", Map.of("organization", List.of(ACME)), "the token names no organization"),
        Arguments.of("an empty claim", Map.of("organization", Map.of()),
            "the token must name exactly one organization"),
        Arguments.of("two companies", Map.of("organization", twoCompanies),
            "the token must name exactly one organization"));
  }

  private void expectAuthorities(Jwt token, String... expectedAuthorities) {
    StepVerifier.create(converter.convert(token))
        .assertNext(authentication -> assertThat(authentication.getAuthorities())
            .as("%s", token.getClaims())
            .extracting(GrantedAuthority::getAuthority)
            .containsExactlyInAnyOrder(expectedAuthorities))
        .verifyComplete();
  }

  private static Jwt tokenOfAcmeWithResourceAccess(Object resourceAccess) {
    return tokenOfAcme(Map.of("resource_access", resourceAccess));
  }

  private static Jwt tokenOfAcme(Object entry) {
    return tokenBuilder().claim("organization", Map.of(ACME, entry)).build();
  }

  private static Jwt.Builder tokenBuilder() {
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject("sub-alice");
  }
}

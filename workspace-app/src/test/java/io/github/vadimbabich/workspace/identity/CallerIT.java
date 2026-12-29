package io.github.vadimbabich.workspace.identity;

import static io.github.vadimbabich.workspace.support.FailingEndpoints.CURRENT_AUTHENTICATION;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.CURRENT_CALLER;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
class CallerIT {

  private static final String ALICE = "sub-alice";
  private static final ParameterizedTypeReference<Map<String, Object>> PROBLEM = new ParameterizedTypeReference<>() {
  };

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerResolver callers;

  @BeforeEach
  void seedTwoCompanies() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
  }

  @Test
  void aFirstRequestCreatesTheUserRowFromTheToken() {
    currentCallerAs(TestCallers.memberOf(ACME, ALICE)).expectStatus().isOk();

    StepVerifier.create(userRowsOfAlice())
        .expectNext(List.of("acme"))
        .verifyComplete();
  }

  @Test
  void theHandlerSeesTheCallerOfTheRequest() {
    Caller caller = currentCallerAs(TestCallers.memberOf(GLOBEX, ALICE))
        .expectStatus().isOk()
        .expectBody(Caller.class)
        .returnResult().getResponseBody();

    assertThat(caller).isNotNull();
    assertThat(caller.sub()).isEqualTo(ALICE);
    assertThat(caller.companyId()).isEqualTo(2L);
  }

  @Test
  void theRequestsAuthenticationIsTheResolvedCaller() {
    Map<String, Object> authentication = client.mutateWith(TestCallers.memberOf(GLOBEX, ALICE))
        .get().uri(CURRENT_AUTHENTICATION)
        .exchange()
        .expectStatus().isOk()
        .expectBody(PROBLEM)
        .returnResult().getResponseBody();

    assertThat(authentication)
        .isNotNull()
        .containsEntry("exchangePrincipalName", ALICE)
        .containsEntry("principal", Map.of("companyId", 2, "appUserId", 1, "sub", ALICE));
  }

  @Test
  void aSecondRequestReusesTheRow() {
    currentCallerAs(TestCallers.memberOf(ACME, ALICE)).expectStatus().isOk();
    currentCallerAs(TestCallers.memberOf(ACME, ALICE)).expectStatus().isOk();

    StepVerifier.create(userRowsOfAlice())
        .expectNext(List.of("acme"))
        .verifyComplete();
  }

  @Test
  void concurrentFirstRequestsOfOneUserCreateOneRow() {
    Jwt token = tokenOfAliceIn(ACME);

    Mono<List<Long>> callerIds = Flux.range(1, 20)
        .flatMap(_ -> callers.resolve(token))
        .map(Caller::appUserId)
        .distinct()
        .collectList();

    StepVerifier.create(callerIds)
        .assertNext(distinctIds -> assertThat(distinctIds).hasSize(1))
        .verifyComplete();
    StepVerifier.create(userRowsOfAlice())
        .expectNext(List.of("acme"))
        .verifyComplete();
  }

  @Test
  void concurrentFirstRequestsOfOneUserInTwoCompaniesCreateOneRowInEach() {
    Flux<Jwt> tokensOfBothCompanies = Flux.just(tokenOfAliceIn(ACME), tokenOfAliceIn(GLOBEX)).repeat(9);

    Mono<Set<Caller>> distinctCallers = tokensOfBothCompanies
        .flatMap(callers::resolve)
        .collect(Collectors.toSet());

    StepVerifier.create(distinctCallers)
        .assertNext(resolved -> assertThat(resolved).hasSize(2))
        .verifyComplete();
    StepVerifier.create(userRowsOfAlice())
        .expectNext(List.of("acme", "globex"))
        .verifyComplete();
  }

  @Test
  void aRequestInASecondCompanyAddsARowThereAndLeavesTheFirstAlone() {
    currentCallerAs(TestCallers.memberOf(ACME, ALICE)).expectStatus().isOk();
    long acmeRowId = fixtures.appUserIdOf(ACME, ALICE);

    currentCallerAs(TestCallers.memberOf(GLOBEX, ALICE)).expectStatus().isOk();

    StepVerifier.create(userRowsOfAlice())
        .expectNext(List.of("acme", "globex"))
        .verifyComplete();
    assertThat(fixtures.appUserIdOf(ACME, ALICE)).isEqualTo(acmeRowId);
  }

  @Test
  void changedDisplayFieldsAreRefreshed() {
    currentCallerAs(TestCallers.memberOf(ACME, ALICE)).expectStatus().isOk();

    JwtMutator renamed = mockJwt().jwt(token -> token
        .subject(ALICE)
        .claim("organization", TestCallers.organizationClaimFor(ACME))
        .claim("preferred_username", "alice")
        .claim("email", "alice@example.org"));
    currentCallerAs(renamed).expectStatus().isOk();

    StepVerifier.create(fixtures.sql("select username || ' ' || email from app_user where sub = 'sub-alice'")
            .map(row -> Objects.requireNonNull(row.get(0, String.class)))
            .one())
        .expectNext("alice alice@example.org")
        .verifyComplete();
  }

  @Test
  void aTokenWithoutAnOrganizationIsRefusedAndWritesNothing() {
    expectRefusedWithoutARow(TestCallers.withoutOrganization(ALICE));
  }

  @Test
  void aTokenWithTwoOrganizationsIsRefusedAndWritesNothing() {
    expectRefusedWithoutARow(TestCallers.withOrganizationClaim(ALICE, Map.of(ACME, Map.of(), GLOBEX, Map.of())));
  }

  @Test
  void aTokenNamingAnUnknownOrganizationIsRefusedAndWritesNothing() {
    expectRefusedWithoutARow(TestCallers.memberOf("initech", ALICE));
  }

  @Test
  void aTokenWithoutASubjectIsRefusedAndWritesNothing() {
    JwtMutator withoutSubject = mockJwt().jwt(token -> token
        .claim("organization", TestCallers.organizationClaimFor(ACME))
        .claims(claims -> claims.remove("sub")));

    currentCallerAs(withoutSubject)
        .expectStatus().isEqualTo(HttpStatus.UNAUTHORIZED)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);

    Mono<Long> userRows = fixtures.sql("select count(*) from app_user")
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one();

    StepVerifier.create(userRows)
        .expectNext(0L)
        .verifyComplete();
  }

  @Test
  void aUserMarkedInactiveInTheTokensCompanyIsRefused() {
    currentCallerAs(TestCallers.memberOf(ACME, ALICE)).expectStatus().isOk();
    fixtures.markInactive(ALICE);

    currentCallerAs(TestCallers.memberOf(ACME, ALICE))
        .expectStatus().isEqualTo(HttpStatus.UNAUTHORIZED)
        .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
  }

  private void expectRefusedWithoutARow(JwtMutator caller) {
    Map<String, Object> problem = currentCallerAs(caller)
        .expectStatus().isEqualTo(HttpStatus.UNAUTHORIZED)
        .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody(PROBLEM)
        .returnResult().getResponseBody();

    assertThat(problem).containsEntry("type", ProblemTypes.BASE + "unauthenticated");
    StepVerifier.create(userRowsOfAlice())
        .expectNext(List.of())
        .verifyComplete();
  }

  private static Jwt tokenOfAliceIn(String companyAlias) {
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject(ALICE)
        .claim("organization", TestCallers.organizationClaimFor(companyAlias))
        .build();
  }

  private WebTestClient.ResponseSpec currentCallerAs(JwtMutator caller) {
    return client.mutateWith(caller).get().uri(CURRENT_CALLER).exchange();
  }

  private Mono<List<String>> userRowsOfAlice() {
    return fixtures.sql("""
            select c.alias from app_user u join company c on c.company_id = u.company_id where u.sub = '%s'
            order by c.alias
            """.formatted(ALICE))
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList();
  }
}

package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.API_ROLES;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeAdministrator;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingNoRole;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static io.github.vadimbabich.workspace.support.TestCallers.withoutOrganization;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.ContractDocument;
import io.github.vadimbabich.workspace.support.ContractDocument.Operation;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.Locale;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

// Driven by the contract, so a new operation is covered without a new test.
@WorkspaceIntegrationTest
@DisplayName("Operation roles")
class OperationRolesIT {

  private static final String ANY_IDENTIFIER = "1";
  private static final String UNKNOWN_COMPANY = "initech";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @BeforeEach
  void seedTheCallersCompany() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme')");
  }

  @Test
  void everyOperationRefusesACallerWithoutItsRoleWithThePermissionDeniedProblem() {
    for (Operation operation : ContractDocument.operations()) {
      requestAs(holdingNoRole(alice()), operation)
          .expectStatus().isForbidden()
          .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
          .expectBody()
          .jsonPath("$.type").isEqualTo(ProblemTypes.PERMISSION_DENIED)
          .jsonPath("$.title").isEqualTo("Permission denied")
          .jsonPath("$.status").isEqualTo(HttpStatus.FORBIDDEN.value())
          .jsonPath("$.traceId").value(String.class, traceId -> assertThat(traceId).matches("[0-9a-f]{32}"));
    }
  }

  @Test
  @DisplayName("HEAD, which WebFlux serves with the GET handler, needs the role as well")
  void aHeadRequestOnAnOperationsPathRequiresTheOperationsRole() {
    for (Operation operation : ContractDocument.operations()) {
      String concretePath = concretePathOf(operation);

      client.mutateWith(holdingNoRole(alice())).head().uri(concretePath).exchange()
          .expectStatus().isForbidden();
    }
  }

  @Test
  @DisplayName("every operation serves a caller holding its role as the realm issues it, with the roles it includes")
  void everyOperationServesACallerHoldingItsRoleAsTheRealmIssuesIt() {
    for (Operation operation : ContractDocument.operations()) {
      String requiredRole = operation.requiredRoles().getFirst();

      requestAs(holdingOnly(alice(), rolesTheRealmIssuesWith(requiredRole)), operation)
          .expectStatus().value(status -> assertThat(status)
              .as("%s %s with the role %s", operation.method(), operation.path(), requiredRole)
              .isNotIn(HttpStatus.UNAUTHORIZED.value(), HttpStatus.FORBIDDEN.value()));
    }
  }

  @Test
  @DisplayName("every operation refuses a caller holding every role but its own: those below it, or all of the "
      + "API's for the administrator's")
  void everyOperationRefusesACallerOneRoleTooLow() {
    for (Operation operation : ContractDocument.operations()) {
      String requiredRole = operation.requiredRoles().getFirst();

      requestAs(holdingOnly(alice(), rolesShortOf(requiredRole)), operation)
          .expectStatus().isForbidden()
          .expectBody()
          .jsonPath("$.type").isEqualTo(ProblemTypes.PERMISSION_DENIED);
    }
  }

  @Test
  void theAdministratorsRoleAloneOpensNoOperationOnAnItem() {
    for (Operation operation : ContractDocument.operations()) {
      if (!operation.requiredRoles().contains(ADMINISTRATOR_ROLE)) {
        requestAs(acmeAdministrator(), operation)
            .expectStatus().isForbidden()
            .expectBody()
            .jsonPath("$.type").isEqualTo(ProblemTypes.PERMISSION_DENIED);
      }
    }
  }

  @Test
  @DisplayName("a caller holding no role is refused before being resolved: no role in an unknown organization is 403")
  void aCallerHoldingNoRoleIsRefusedBeforeBeingResolved() {
    for (Operation operation : ContractDocument.operations()) {
      requestAs(holdingNoRole(memberOf(UNKNOWN_COMPANY, ALICE)), operation)
          .expectStatus().isForbidden();
    }
  }

  @Test
  void aCallerRefusedForHoldingNoRoleLeavesNoUserRow() {
    for (Operation operation : ContractDocument.operations()) {
      requestAs(holdingNoRole(alice()), operation)
          .expectStatus().isForbidden();
    }

    Mono<Long> userRows = fixtures.sql("select count(*) from app_user")
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one();

    StepVerifier.create(userRows)
        .expectNext(0L)
        .verifyComplete();
  }

  @Test
  @DisplayName("a caller holding no role is refused before its parameters are validated: a bad limit is 403")
  void aCallerHoldingNoRoleIsRefusedBeforeItsParametersAreValidated() {
    client.mutateWith(holdingNoRole(alice())).get().uri("/api/v1/top-level-folders?limit=0").exchange()
        .expectStatus().isForbidden();
  }

  @Test
  @DisplayName("a caller below the write role is refused before a write's media type is looked at: 403, not 415")
  void aCallerBelowTheWriteRoleIsRefusedBeforeTheBodysMediaTypeIsLookedAt() {
    client.mutateWith(holdingOnly(alice(), "list", "read")).post().uri("/api/v1/top-level-folders")
        .contentType(MediaType.TEXT_PLAIN)
        .bodyValue("Finance")
        .exchange()
        .expectStatus().isForbidden()
        .expectBody()
        .jsonPath("$.type").isEqualTo(ProblemTypes.PERMISSION_DENIED);
  }

  @Test
  @DisplayName("a method no operation offers is refused below the write role too, and named above it")
  void aMethodNoOperationOffersNeedsTheWriteRoleBeforeItIsNamed() {
    client.mutateWith(holdingOnly(alice(), "list", "read")).delete().uri("/api/v1/top-level-folders").exchange()
        .expectStatus().isForbidden();

    client.mutateWith(alice()).delete().uri("/api/v1/top-level-folders").exchange()
        .expectStatus().isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
  }

  @Test
  void aCallerHoldingTheRoleButNoOrganizationIsStillUnauthenticated() {
    for (Operation operation : ContractDocument.operations()) {
      String requiredRole = operation.requiredRoles().getFirst();

      requestAs(holdingOnly(withoutOrganization(ALICE), rolesTheRealmIssuesWith(requiredRole)), operation)
          .expectStatus().isUnauthorized();
    }
  }

  private WebTestClient.ResponseSpec requestAs(JwtMutator caller, Operation operation) {
    HttpMethod method = HttpMethod.valueOf(operation.method().toUpperCase(Locale.ROOT));

    return client.mutateWith(caller).method(method).uri(concretePathOf(operation)).exchange();
  }

  private static String[] rolesTheRealmIssuesWith(String requiredRole) {
    if (ADMINISTRATOR_ROLE.equals(requiredRole)) {
      return new String[] {ADMINISTRATOR_ROLE};
    }

    List<String> rolesUpToTheRequiredOne = API_ROLES.subList(0, API_ROLES.indexOf(requiredRole) + 1);

    return rolesUpToTheRequiredOne.toArray(String[]::new);
  }

  private static String[] rolesShortOf(String requiredRole) {
    if (ADMINISTRATOR_ROLE.equals(requiredRole)) {
      return API_ROLES.toArray(String[]::new);
    }

    List<String> rolesBelowTheRequiredOne = API_ROLES.subList(0, API_ROLES.indexOf(requiredRole));

    return rolesBelowTheRequiredOne.toArray(String[]::new);
  }

  private static String concretePathOf(Operation operation) {
    return operation.path().replaceAll("\\{[^}]+}", ANY_IDENTIFIER);
  }
}

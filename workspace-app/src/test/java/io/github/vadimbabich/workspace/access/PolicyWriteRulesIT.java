package io.github.vadimbabich.workspace.access;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.SqlStates.INSUFFICIENT_PRIVILEGE;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Readable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Policy writes in the database")
class PolicyWriteRulesIT {

  private static final String ROLE_ASSIGN = "5";
  private static final String INSERT_A_POLICY = """
      insert into acl.access_policy (company_id, node_id, attributes, level, set_by)
      values (%d, %d, '{}', 2, 'sub-alice')
      returning true
      """;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long acme;
  private long globex;
  private long acmeRoot;
  private long reports;

  @BeforeEach
  void seedTwoCompaniesAndAFolder() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.writeDefaultPolicy("acme");
    fixtures.writeDefaultPolicy("globex");

    acme = fixtures.companyIdOf("acme");
    globex = fixtures.companyIdOf("globex");
    acmeRoot = fixtures.rootOf("acme");

    fixtures.insertChildren(acmeRoot, "kind_rank, name", "(0, 'reports')");
    reports = fixtures.idOf("acme", "reports");
  }

  @Test
  @DisplayName("the application role sets a policy on an item of the caller's company, timed by the database")
  void theApplicationRoleSetsAPolicyTimedByTheDatabase() {
    String insert = """
        insert into acl.access_policy (company_id, node_id, attributes, level, set_by)
        values (%d, %d, '{}', 2, 'sub-alice')
        returning set_at = now()
        """.formatted(acme, reports);

    StepVerifier.create(flagsAsAlice(insert))
        .expectNext(List.of(true))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"set_at", "access_policy_id"})
  void theApplicationRoleInsertsNoColumnTheDatabaseFills(String filledColumn) {
    String insert = """
        insert into acl.access_policy (company_id, node_id, attributes, level, set_by, %s)
        overriding system value
        values (%d, %d, '{}', 2, 'sub-alice', default)
        returning true
        """.formatted(filledColumn, acme, reports);

    StepVerifier.create(flagsAsAlice(insert))
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  @Test
  @DisplayName("a level set anew is timed anew, whoever writes it")
  void aLevelSetAnewIsTimedAnew() {
    fixtures.run("""
        insert into acl.access_policy (company_id, node_id, attributes, level, set_at)
        values (%d, %d, '{}', 2, now() - interval '1 day')
        """.formatted(acme, reports));
    String newLevel = """
        update acl.access_policy set level = 3, set_by = 'sub-alice' where node_id = %d
        returning set_at = now() and set_by = 'sub-alice'
        """.formatted(reports);

    StepVerifier.create(flagsAsAlice(newLevel))
        .expectNext(List.of(true))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "update acl.access_policy set attributes = '{\"sub\": \"sub-alice\"}' where node_id = %d",
      "update acl.access_policy set node_id = node_id where node_id = %d",
      "update acl.access_policy set company_id = company_id where node_id = %d",
      "update acl.access_policy set set_at = now() where node_id = %d"
  })
  @DisplayName("the application role changes nothing of a policy but its level and who set it")
  void theApplicationRoleChangesNothingOfAPolicyButItsLevelAndSetter(String statement) {
    fixtures.writePolicy(reports, EVERYONE, LEVEL_READ);
    String refusedWrite = statement.formatted(reports) + " returning true";

    StepVerifier.create(flagsAsAlice(refusedWrite))
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  @Test
  void theApplicationRoleRemovesAPolicyOfTheCallersCompany() {
    fixtures.writePolicy(reports, EVERYONE, LEVEL_READ);
    String removal = "delete from acl.access_policy where node_id = %d returning true".formatted(reports);

    StepVerifier.create(flagsAsAlice(removal))
        .expectNext(List.of(true))
        .verifyComplete();
  }

  @Test
  void aPolicyForAnotherCompanyIsRefusedByTheRowPolicy() {
    String insertIntoGlobex = INSERT_A_POLICY.formatted(globex, fixtures.rootOf("globex"));

    StepVerifier.create(flagsAsAlice(insertIntoGlobex))
        .expectErrorSatisfies(refusal -> assertThat(refusal)
            .hasMessageContaining("new row violates row-level security policy for table \"access_policy\""))
        .verify();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "insert into acl.access_policy (company_id, node_id, attributes, level, set_by) "
          + "values (%1$d, %2$d, '{\"sub\": \"sub-alice\"}', 5, 'sub-alice')",
      "update acl.access_policy set level = 5, set_by = 'sub-alice' where node_id = %2$d",
      "delete from acl.access_policy where node_id = %2$d"
  })
  @DisplayName("the application role neither adds to, changes nor removes the company's default on the root")
  void theApplicationRoleLeavesTheCompanysDefaultAlone(String statement) {
    String writeOnTheRoot = statement.formatted(acme, acmeRoot) + " returning true";

    StepVerifier.create(flagsAsAlice(writeOnTheRoot))
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();

    assertThat(fixtures.rowsOf("acl.access_policy where level = 4 and attributes = '{}' and node_id = " + acmeRoot))
        .isEqualTo(1);
  }

  private Mono<List<Boolean>> flagsAsAlice(String statement) {
    Map<String, String> alice = CallerDatabase.settingsOf(ALICE, acme, attributesOf(ALICE), ROLE_ASSIGN);

    return callers.readWithSettings(alice, statement, PolicyWriteRulesIT::flagIn).collectList();
  }

  private static Boolean flagIn(Readable row) {
    return Objects.requireNonNull(row.get(0, Boolean.class));
  }
}

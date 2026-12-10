package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** Each database mechanism keeps its rule whatever a session brings: a temporary table, a setting, a mode. */
@WorkspaceIntegrationTest
class MechanismHardeningIT {

  private static final String SHADOWING_NODE_TABLE =
      "create temporary table node on commit drop as select * from public.node with no data";

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long projectsId;

  @BeforeEach
  void seedAFolderWithAFile() {
    projectsId = fixtures.seedAcmeWithFolder("projects");
    fixtures.insertChildren(projectsId, "kind_rank, name", "(1, 'brief.txt')");
  }

  @Test
  @DisplayName("a temporary node table does not catch a new company's root folder")
  void aTemporaryNodeTableDoesNotCatchANewCompanysRootFolder() {
    fixtures.run("""
        do $$
        begin
          %s;
          insert into company (alias, name) values ('initech', 'Initech');
        end
        $$
        """.formatted(SHADOWING_NODE_TABLE));

    StepVerifier.create(countOf("""
            select count(*) from public.node join company using (company_id)
            where company.alias = 'initech' and node.parent_id is null
            """))
        .expectNext(1L)
        .verifyComplete();
  }

  @Test
  @DisplayName("the triggers keep their rules under foreign settings and immediate constraints")
  void theTriggersKeepTheirRulesUnderForeignSettingsAndImmediateConstraints() {
    fixtures.run("""
        do $$
        begin
          perform set_config('workspace.company_id', '999', true);
          perform set_config('workspace.caller', 'sub-intruder', true);
          perform set_config('workspace.attributes', '{"sub": "sub-intruder"}', true);
          perform set_config('workspace.role_level', '5', true);
          set constraints all immediate;
          insert into company (alias, name) values ('initech', 'Initech');
          insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
          values (1, %d, 1, 'notes.txt', 'seed', 'seed');
        end
        $$
        """.formatted(projectsId));

    StepVerifier.create(countOf("""
            select count(*) from node join company using (company_id)
            where company.alias = 'initech' and node.parent_id is null
            """))
        .expectNext(1L)
        .verifyComplete();
    StepVerifier.create(countOf("""
            select count(*) from node
            where name = 'notes.txt' and modified_by = created_by and modified_at = created_at and media_kind = 4
            """))
        .expectNext(1L)
        .verifyComplete();
  }

  @Test
  @DisplayName("a temporary node table does not change what the application role's permission view sees")
  void aTemporaryNodeTableDoesNotChangeThePermissionView() {
    Flux<Long> visibleItems = readAsAliceBesideAShadowTable("select count(*) from acl.node_permission where visible");

    StepVerifier.create(visibleItems)
        .expectNext(2L)
        .verifyComplete();
  }

  @Test
  @DisplayName("a temporary node table does not change what a walk below a folder reaches")
  void aTemporaryNodeTableDoesNotChangeASubtreeWalk() {
    Flux<Long> itemsBelow = readAsAliceBesideAShadowTable(
        "select count(*) from acl.subtree_permission_of(" + projectsId + ")");

    StepVerifier.create(itemsBelow)
        .expectNext(1L)
        .verifyComplete();
  }

  private Flux<Long> readAsAliceBesideAShadowTable(String query) {
    Map<String, String> aliceInAcme = CallerDatabase.settingsOf(ALICE, 1, attributesOf(ALICE), "5");

    return callers.readAfter(SHADOWING_NODE_TABLE, aliceInAcme, query, row -> Objects.requireNonNull(row.get(0, Long.class)));
  }

  private Flux<Long> countOf(String query) {
    return fixtures.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .all();
  }
}

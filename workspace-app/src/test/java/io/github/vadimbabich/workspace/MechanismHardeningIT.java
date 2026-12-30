package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.SqlStates.STORAGE_LIMIT_REACHED;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

// Each database mechanism keeps its rule whatever a session brings: a temporary table, a setting, a mode.
@WorkspaceIntegrationTest
class MechanismHardeningIT {

  private static final String SHADOWING_NODE_TABLE =
      "create temporary table node on commit drop as select * from public.node with no data";

  private static final String SHADOWING_STORAGE_TABLES = """
      create temporary table storage_default on commit drop as select * from public.storage_default with no data;
      create temporary table company_storage on commit drop as select * from public.company_storage with no data;
      create temporary table user_storage on commit drop as select * from public.user_storage with no data;
      """;
  private static final String FOREIGN_SETTINGS = """
      select set_config('workspace.caller', 'sub-intruder', true),
             set_config('workspace.attributes', '{"sub": "sub-intruder"}', true),
             set_config('workspace.role_level', '0', true),
             set_config('workspace.stands_in', 'true', true);
      """;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long projectsId;
  private long briefId;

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

  static Stream<Arguments> whatASessionBringsToAnUpload() {
    return Stream.of(
        Arguments.of("constraints checked at once", "set constraints all immediate;", ""),
        Arguments.of("shadowing temporary tables", SHADOWING_STORAGE_TABLES, ""),
        Arguments.of("foreign settings", FOREIGN_SETTINGS, ""),
        Arguments.of("another company named before the commit", "", companySetTo("2")),
        Arguments.of("no company named before the commit", "", companySetTo("")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whatASessionBringsToAnUpload")
  @DisplayName("both storage limits hold for the application role, and an upload's own company and author are charged")
  void bothStorageLimitsHoldWhateverASessionBrings(String condition, String beforeTheUpload, String afterTheUpload) {
    seedForUploadsBesideAnotherCompany();
    fixtures.limitUserStorage(1, ALICE, 100);

    StepVerifier.create(uploadedByAlice(beforeTheUpload, 101, afterTheUpload))
        .expectErrorSatisfies(refusedWith(STORAGE_LIMIT_REACHED))
        .verify();
    StepVerifier.create(uploadedByAlice(beforeTheUpload, 60, afterTheUpload))
        .verifyComplete();

    fixtures.limitUserStorage(1, ALICE, 1_000);
    fixtures.limitCompanyStorage(1, 100);

    StepVerifier.create(uploadedByAlice(beforeTheUpload, 41, afterTheUpload))
        .expectErrorSatisfies(refusedWith(STORAGE_LIMIT_REACHED))
        .verify();
    assertThat(fixtures.rowsOf("company_storage where company_id = 1 and used_bytes = 60")).isOne();
    assertThat(fixtures.rowsOf("user_storage where company_id = 1 and sub = '%s' and used_bytes = 60".formatted(ALICE)))
        .isOne();
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("an upload by the application role is charged and its purge releases it, also beside shadowing tables")
  void anUploadIsChargedAndAPurgeReleasesItForTheApplicationRole() {
    seedForUploadsBesideAnotherCompany();

    StepVerifier.create(uploadedByAlice("", 60, ""))
        .verifyComplete();
    assertThat(fixtures.rowsOf("company_storage where company_id = 1 and used_bytes = 60")).isOne();

    fixtures.trash(briefId);
    StepVerifier.create(runAsAlice(SHADOWING_STORAGE_TABLES + "delete from purgeable_item where node_id = " + briefId))
        .verifyComplete();

    assertThat(fixtures.rowsOf("version")).isZero();
    assertThat(fixtures.rowsOf("company_storage where company_id = 1 and used_bytes = 0")).isOne();
    assertThat(fixtures.rowsOf("user_storage where company_id = 1 and used_bytes = 0")).isOne();
  }

  @Test
  @DisplayName("a version uploaded and purged in one transaction by the application role leaves nothing charged")
  void aVersionPurgedInTheTransactionOfItsUploadLeavesNothingCharged() {
    seedForUploadsBesideAnotherCompany();
    String trashedAndPurged = FixtureDatabase.trashing(briefId)
        + "; delete from purgeable_item where node_id = " + briefId;

    StepVerifier.create(uploadedByAlice("", 60, trashedAndPurged))
        .verifyComplete();

    assertThat(fixtures.rowsOf("version")).isZero();
    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  @Test
  @DisplayName("the application role repairs a wrong counter, also beside shadowing temporary tables")
  void theApplicationRoleRepairsAWrongCounterBesideShadowingTables() {
    seedForUploadsBesideAnotherCompany();
    fixtures.run(versionBy(ALICE, briefId, 60));
    fixtures.run("update company_storage set used_bytes = 7 where company_id = 1");
    fixtures.run("update user_storage set used_bytes = 7 where company_id = 1");

    StepVerifier.create(runAsAlice(SHADOWING_STORAGE_TABLES + "select * from repair_storage_counters(1)"))
        .verifyComplete();

    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
  }

  private void seedForUploadsBesideAnotherCompany() {
    fixtures.insertGlobex();
    fixtures.limitUserStorage(2, ALICE, 1);
    fixtures.limitCompanyStorage(2, 1);
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/brief/1')");
    briefId = fixtures.idOf(ACME, "brief.txt");
  }

  private static String companySetTo(String companyId) {
    return "select set_config('workspace.company_id', '%s', true)".formatted(companyId);
  }

  private Mono<Void> uploadedByAlice(String beforeTheUpload, long sizeBytes, String afterTheUpload) {
    return runAsAlice(beforeTheUpload + versionBy(ALICE, briefId, sizeBytes) + ";" + afterTheUpload);
  }

  private Mono<Void> runAsAlice(String statements) {
    Map<String, String> aliceInAcme = CallerDatabase.settingsOf(ALICE, 1, attributesOf(ALICE), "5");

    return callers.readWithSettings(aliceInAcme, statements, _ -> true).then();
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

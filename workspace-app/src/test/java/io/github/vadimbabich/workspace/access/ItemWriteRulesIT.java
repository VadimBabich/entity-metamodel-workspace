package io.github.vadimbabich.workspace.access;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.SqlStates.CHECK_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.FOREIGN_KEY_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.INSUFFICIENT_PRIVILEGE;
import static io.github.vadimbabich.workspace.support.SqlStates.UNIQUE_VIOLATION;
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
@DisplayName("Item writes in the database")
class ItemWriteRulesIT {

  private static final String ROLE_READ = "2";
  private static final String ROLE_WRITE = "3";
  private static final String INSERT_A_FOLDER = """
      insert into node (company_id, parent_id, kind_rank, name, size_bytes, media_kind, user_metadata, created_by, owner)
      values (%d, %d, 0, 'drafts', 0, 0, '{}', 'sub-alice', 'sub-alice')
      returning revision = 0 and modified_by = 'sub-alice' and modified_at = created_at
      """;
  private static final String ROOT_CAN_WRITE = "select can_write from acl.root_permission";

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long acme;
  private long globex;
  private long reports;

  @BeforeEach
  void seedTwoCompaniesAndAFolder() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.writeDefaultPolicy("acme");
    fixtures.writeDefaultPolicy("globex");
    fixtures.insertChildren(fixtures.rootOf("acme"), "kind_rank, name", "(0, 'reports')");

    acme = fixtures.companyIdOf("acme");
    globex = fixtures.companyIdOf("globex");
    reports = fixtures.idOf("acme", "reports");
  }

  @Test
  void theApplicationRoleInsertsAFolderOfTheCallersCompany() {
    String insert = INSERT_A_FOLDER.formatted(acme, reports);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), insert))
        .assertNext(startsUnchanged -> assertThat(startsUnchanged).containsExactly(true))
        .verifyComplete();
  }

  @Test
  void theApplicationRolesInsertForAnotherCompanyIsRefusedByTheRowPolicy() {
    String insertIntoGlobex = INSERT_A_FOLDER.formatted(globex, fixtures.rootOf("globex"));

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), insertIntoGlobex))
        .expectErrorSatisfies(refusal -> assertThat(refusal)
            .hasMessageContaining("new row violates row-level security policy for table \"node\""))
        .verify();
  }

  @ParameterizedTest
  @ValueSource(strings = {"created_at", "modified_at", "deleted_at"})
  void theApplicationRoleInsertsNoColumnTheDatabaseFills(String filledColumn) {
    String insert = """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner, %s)
        values (%d, %d, 0, 'drafts', 'sub-alice', 'sub-alice', now())
        returning true
        """.formatted(filledColumn, acme, reports);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), insert))
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  @Test
  void aRenameByTheApplicationRoleIsALaterModificationAtTheNextRevision() {
    String rename = """
        update node set name = 'accounts', modified_by = 'sub-alice' where node_id = %d
        returning revision = 1 and modified_by = 'sub-alice' and modified_at > created_at
        """.formatted(reports);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), rename))
        .assertNext(renamed -> assertThat(renamed).containsExactly(true))
        .verifyComplete();
  }

  @Test
  @DisplayName("a rename never moves the last modification back: a version may carry a later time than now")
  void aRenameNeverMovesTheLastModificationBack() {
    fixtures.run("update node set modified_at = now() + interval '1 day' where node_id = " + reports);
    String rename = """
        update node set name = 'accounts', modified_by = 'sub-alice' where node_id = %d
        returning modified_at > now() + interval '23 hours'
        """.formatted(reports);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), rename))
        .assertNext(keptTheLaterTime -> assertThat(keptTheLaterTime).containsExactly(true))
        .verifyComplete();
  }

  @Test
  void everyUpdateOfAnItemRaisesItsRevisionWhoeverWritesIt() {
    fixtures.insertChildren(reports, "kind_rank, name", "(1, 'q1.pdf')");
    long file = fixtures.idOf("acme", "q1.pdf");

    fixtures.run("update node set owner = 'sub-heidi' where node_id = " + file);
    fixtures.writeVersion(file, "key-1", 10, "2026-01-01T00:00:00Z");

    StepVerifier.create(revisionOf(file))
        .expectNext(2L)
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "update node set owner = 'sub-alice' where node_id = %d",
      "update node set created_by = 'sub-alice' where node_id = %d",
      "update node set modified_at = now() where node_id = %d",
      "update node set revision = 0 where node_id = %d",
      "delete from node where node_id = %d"
  })
  void theApplicationRoleChangesNothingOfAnItemButItsPlaceNameModifierAndTrashMark(String statement) {
    String refusedWrite = statement.formatted(reports) + " returning true";

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), refusedWrite))
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "update node set name = 'taken', modified_by = 'sub-alice' where node_id = %d returning true",
      "update node set deleted_at = now() where node_id = %d returning true"
  })
  void anItemOfAnotherCompanyIsNeitherRenamedNorTrashed(String statement) {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%d, %d, 0, 'plans', 'seed', 'seed')
        """.formatted(globex, fixtures.rootOf("globex")));
    String writeInAnotherCompany = statement.formatted(fixtures.idOf("globex", "plans"));

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), writeInAnotherCompany))
        .assertNext(writtenRows -> assertThat(writtenRows).isEmpty())
        .verifyComplete();
  }

  @Test
  void aMoveIsTimedByTheDatabase() {
    String move = "update node set parent_id = parent_id where node_id = %d returning modified_at > created_at"
        .formatted(reports);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), move))
        .expectNext(List.of(true))
        .verifyComplete();
  }

  @Test
  void anItemIsNotMovedUnderAnotherCompanysFolder() {
    String move = "update node set parent_id = %d where node_id = %d returning true"
        .formatted(fixtures.rootOf("globex"), reports);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), move))
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aCallerTheRootsPolicyGivesWriteMayWriteUnderTheRoot() {
    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), ROOT_CAN_WRITE))
        .assertNext(canWrite -> assertThat(canWrite).containsExactly(true))
        .verifyComplete();
  }

  @Test
  void theRolesCeilingHoldsOnTheRoot() {
    StepVerifier.create(flagsAs(aliceAt(ROLE_READ), ROOT_CAN_WRITE))
        .assertNext(canWrite -> assertThat(canWrite).containsExactly(false))
        .verifyComplete();
  }

  @Test
  void aRootPolicyBelowWriteLetsNobodyWriteUnderTheRoot() {
    fixtures.run("delete from acl.access_policy where company_id = " + acme);
    fixtures.writePolicy(fixtures.rootOf("acme"), EVERYONE, LEVEL_READ);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), ROOT_CAN_WRITE))
        .assertNext(canWrite -> assertThat(canWrite).containsExactly(false))
        .verifyComplete();
  }

  @Test
  void aRootWithoutAPolicyLetsNobodyWriteUnderIt() {
    fixtures.run("delete from acl.access_policy where company_id = " + acme);

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), ROOT_CAN_WRITE))
        .assertNext(canWrite -> assertThat(canWrite).containsExactly(false))
        .verifyComplete();
  }

  @Test
  @DisplayName("the root's permission has one row, the caller's company's: another company's root is not there")
  void theRootsPermissionDescribesTheCallersCompanyOnly() {
    String rootsDescribed = "select node_id = %d from acl.root_permission".formatted(fixtures.rootOf("acme"));

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), rootsDescribed))
        .assertNext(isAcmesRoot -> assertThat(isAcmesRoot).containsExactly(true))
        .verifyComplete();
  }

  @Test
  @DisplayName("depth counts the folders from the top level down: the root 0, a top-level folder 1, its child 2")
  void depthCountsTheFoldersFromTheTopLevelDown() {
    fixtures.insertChildren(reports, "kind_rank, name", "(0, 'quarterly')");
    String depths = """
        select depth = case name when '' then 0 when 'reports' then 1 when 'quarterly' then 2 end
        from node_depth join node using (company_id, node_id)
        order by depth
        """;

    StepVerifier.create(flagsAs(aliceAt(ROLE_WRITE), depths))
        .assertNext(asExpected -> assertThat(asExpected).containsExactly(true, true, true))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"Reports", "REPORTS", "reports"})
  @DisplayName("whoever writes, a live sibling holds its name in every case")
  void aLiveSiblingHoldsItsNameInEveryCase(String nameInAnotherCase) {
    String insert = """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%d, %d, 0, '%s', 'seed', 'seed')
        """.formatted(acme, fixtures.rootOf("acme"), nameInAnotherCase);

    StepVerifier.create(fixtures.sql(insert).then())
        .expectErrorSatisfies(refusedWith(UNIQUE_VIOLATION))
        .verify();
  }

  @Test
  @DisplayName("a Turkish capital dotted I does not fold to i: the fold is the same in every language")
  void theFoldIsTheSameInEveryLanguage() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%1$d, %2$d, 0, 'D\u0130\u015e', 'seed', 'seed'), (%1$d, %2$d, 0, 'di\u015f', 'seed', 'seed')
        """.formatted(acme, reports));

    StepVerifier.create(revisionOf(fixtures.idOf("acme", "di\u015f")))
        .expectNext(0L)
        .verifyComplete();
  }

  @Test
  @DisplayName("whoever writes, a name holds only characters Unicode has assigned: the fold of the others is not fixed")
  void aNameHoldsOnlyAssignedCharacters() {
    String insert = """
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%d, %d, 0, 'unassigned\u0378', 'seed', 'seed')
        """.formatted(acme, reports);

    StepVerifier.create(fixtures.sql(insert).then())
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  private Map<String, String> aliceAt(String roleLevel) {
    return CallerDatabase.settingsOf(ALICE, acme, attributesOf(ALICE), roleLevel);
  }

  private Mono<List<Boolean>> flagsAs(Map<String, String> caller, String statement) {
    return callers.readWithSettings(caller, statement, ItemWriteRulesIT::flagIn).collectList();
  }

  private Mono<Long> revisionOf(long nodeId) {
    return fixtures.sql("select revision from node where node_id = " + nodeId)
        .map(row -> Objects.requireNonNull(row.get(0, Long.class)))
        .one();
  }

  private static Boolean flagIn(Readable row) {
    return Objects.requireNonNull(row.get(0, Boolean.class));
  }
}

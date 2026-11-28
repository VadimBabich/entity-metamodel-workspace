package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.SqlStates.CHECK_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.FOREIGN_KEY_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.UNIQUE_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestDatabase.MIGRATION_ROLE;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
class SchemaIT {

  private static final long LARGEST_EXACT_JSON_INTEGER = 9007199254740991L;

  @Autowired
  FixtureDatabase fixtures;

  private long acmeTop;

  @BeforeEach
  void seedTwoCompanies() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %d, 0, 'acme-top', 'seed', 'seed'),
          (2, %d, 0, 'globex-top', 'seed', 'seed')
        """.formatted(fixtures.rootOf("acme"), fixtures.rootOf("globex")));
    acmeTop = fixtures.idOf("acme", "acme-top");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner) values
          (1, %d, 0, 'acme-child', 'seed', 'seed')
        """.formatted(acmeTop));
  }

  @Test
  void aNewCompanyGetsItsRootFolderWithNeitherCreatorNorOwner() {
    Mono<List<String>> roots = namesOf("""
        select company.alias || ' ' || coalesce(node.created_by, '-') || ' ' || coalesce(node.owner, '-')
        from node join company using (company_id) where node.parent_id is null order by company.alias
        """);

    StepVerifier.create(roots)
        .assertNext(rootRows -> assertThat(rootRows).containsExactly("acme - -", "globex - -"))
        .verifyComplete();
  }

  @Test
  void aCompanyHasOneRootFolder() {
    Mono<Void> secondRoot = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, null, 0, 'x', null, null)
        """);

    StepVerifier.create(secondRoot)
        .expectErrorSatisfies(refusedWith(UNIQUE_VIOLATION))
        .verify();
  }

  @Test
  void onlyTheRootFolderHasNoParent() {
    Mono<Void> parentlessFolder = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, null, 0, 'x', 'seed', 'seed')
        """);

    StepVerifier.create(parentlessFolder)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void aPolicyMustBeInItsItemsCompany() {
    Mono<Void> crossCompanyPolicy = statement("""
        insert into acl.access_policy (company_id, node_id, attributes, level) values (2, %d, '{}', 1)
        """.formatted(acmeTop));

    StepVerifier.create(crossCompanyPolicy)
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aScopeHoldsOnePolicyPerSetOfAttributes() {
    fixtures.run("""
        insert into acl.access_policy (company_id, node_id, attributes, level)
        values (1, %d, '{"department": "sales"}', 1)
        """.formatted(acmeTop));

    Mono<Void> secondPolicy = statement("""
        insert into acl.access_policy (company_id, node_id, attributes, level)
        values (1, %d, '{"department": "sales"}', 4)
        """.formatted(acmeTop));

    StepVerifier.create(secondPolicy)
        .expectErrorSatisfies(refusedWith(UNIQUE_VIOLATION))
        .verify();
  }

  @Test
  void aPolicyLevelIsOneOfTheSixLevels() {
    Mono<Void> levelSix = statement("""
        insert into acl.access_policy (company_id, node_id, attributes, level) values (1, %d, '{}', 6)
        """.formatted(acmeTop));

    StepVerifier.create(levelSix)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void aChildMustBeInItsParentsCompany() {
    Mono<Void> crossCompanyChild = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (2, %d, 0, 'x', 'seed', 'seed')
        """.formatted(acmeTop));

    StepVerifier.create(crossCompanyChild)
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aChildCannotMoveToAnotherCompany() {
    StepVerifier.create(statement("update node set company_id = 2 where name = 'acme-child'"))
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }

  @Test
  void aParentWithChildrenCannotMoveToAnotherCompany() {
    StepVerifier.create(statement("update node set company_id = 2 where name = 'acme-top'"))
        .expectErrorSatisfies(refusedWith(FOREIGN_KEY_VIOLATION))
        .verify();
  }



  @Test
  void aFileMustHaveAParent() {
    Mono<Void> topLevelFile = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, null, 1, 'loose.txt', null, null)
        """);

    StepVerifier.create(topLevelFile)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void twoLiveSiblingsCannotShareAName() {
    Mono<Void> duplicateChild = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'acme-child', 'seed', 'seed')
        """.formatted(acmeTop));

    StepVerifier.create(duplicateChild)
        .expectErrorSatisfies(refusedWith(UNIQUE_VIOLATION))
        .verify();
  }

  @Test
  void twoLiveTopLevelFoldersOfOneCompanyCannotShareAName() {
    Mono<Void> duplicateTopLevel = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'acme-top', 'seed', 'seed')
        """.formatted(fixtures.rootOf("acme")));

    StepVerifier.create(duplicateTopLevel)
        .expectErrorSatisfies(refusedWith(UNIQUE_VIOLATION))
        .verify();
  }

  @Test
  void aTrashedSiblingDoesNotHoldItsName() {
    fixtures.run("update node set deleted_at = now() where name = 'acme-child'");

    Mono<Void> reusedName = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'acme-child', 'seed', 'seed')
        """.formatted(acmeTop));

    StepVerifier.create(reusedName)
        .verifyComplete();
  }



  @Test
  void noTableOrColumnIsAReservedWord() {
    Mono<List<String>> reservedNames = namesOf("""
        select c.table_name || '.' || c.column_name
        from information_schema.columns c
        where c.table_schema in ('public', 'acl')
          and (c.table_name in (select word from pg_get_keywords() where catcode = 'R')
            or c.column_name in (select word from pg_get_keywords() where catcode = 'R'))
        """);

    StepVerifier.create(reservedNames)
        .assertNext(names -> assertThat(names).isEmpty())
        .verifyComplete();
  }

  @Test
  void everyForeignKeyRestrictsDeletes() {
    Mono<List<String>> foreignKeyActions = namesOf("""
        select c.conname::text || ' ' || c.confdeltype::text
        from pg_constraint c join pg_namespace n on n.oid = c.connamespace
        where c.contype = 'f' and n.nspname in ('public', 'acl')
        """);

    StepVerifier.create(foreignKeyActions)
        .assertNext(actions -> assertThat(actions)
            .isNotEmpty()
            .allMatch(action -> action.endsWith(" r")))
        .verifyComplete();
  }

  @Test
  void noTableOrColumnIsNamedTenant() {
    Mono<List<String>> tenantNames = namesOf("""
        select table_schema || '.' || table_name || '.' || column_name
        from information_schema.columns
        where table_schema in ('public', 'acl') and (table_name like '%tenant%' or column_name like '%tenant%')
        """);

    StepVerifier.create(tenantNames)
        .assertNext(names -> assertThat(names).isEmpty())
        .verifyComplete();
  }

  @Test
  void theAclSchemaBelongsToTheMigrationRole() {
    Mono<List<String>> aclOwner = namesOf("select pg_get_userbyid(nspowner) from pg_namespace where nspname = 'acl'");

    StepVerifier.create(aclOwner)
        .assertNext(owners -> assertThat(owners).containsExactly(MIGRATION_ROLE))
        .verifyComplete();
  }

  @Test
  void namesCompareByteByByte() {
    Mono<List<String>> nameCollation = namesOf("""
        select collation_name from information_schema.columns where table_name = 'node' and column_name = 'name'
        """);

    StepVerifier.create(nameCollation)
        .assertNext(collations -> assertThat(collations).containsExactly("C"))
        .verifyComplete();
  }

  @Test
  void everyIdentityFitsAnExactJsonInteger() {
    Mono<List<String>> identityLimits = namesOf("""
        select sequencename || ' ' || max_value from pg_sequences where schemaname in ('public', 'acl')
        """);

    StepVerifier.create(identityLimits)
        .assertNext(limits -> assertThat(limits)
            .hasSize(4)
            .allMatch(limit -> limit.endsWith(" " + LARGEST_EXACT_JSON_INTEGER)))
        .verifyComplete();
  }

  private Mono<Void> statement(String sql) {
    return fixtures.sql(sql).then();
  }

  private Mono<List<String>> namesOf(String query) {
    return fixtures.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList();
  }
}

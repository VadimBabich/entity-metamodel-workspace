package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.SqlStates.CHECK_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.FOREIGN_KEY_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.UNIQUE_VIOLATION;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestDatabase.APPLICATION_ROLE;
import static io.github.vadimbabich.workspace.support.TestDatabase.MIGRATION_ROLE;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
  @DisplayName("a file never sits directly under the root: the top level holds folders only")
  void aFileNeverSitsDirectlyUnderTheRoot() {
    Mono<Void> fileUnderTheRoot = statement("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 1, 'loose.txt', 'seed', 'seed')
        """.formatted(fixtures.rootOf("acme")));

    StepVerifier.create(fileUnderTheRoot)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void aFileCannotMoveDirectlyUnderTheRoot() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 1, 'moving.txt', 'seed', 'seed')
        """.formatted(acmeTop));

    Mono<Void> moveToTheRoot = statement("""
        update node set parent_id = %d where name = 'moving.txt'
        """.formatted(fixtures.rootOf("acme")));

    StepVerifier.create(moveToTheRoot)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  @DisplayName("a temporary node table does not hide the root from the top-level rule")
  void aTemporaryNodeTableDoesNotHideTheRootFromTheTopLevelRule() {
    Mono<Void> fileUnderTheRootBesideAShadow = statement("""
        do $$
        begin
          create temporary table node on commit drop as select * from public.node with no data;
          insert into public.node (company_id, parent_id, kind_rank, name, created_by, owner)
          values (1, %d, 1, 'loose.txt', 'seed', 'seed');
        end
        $$
        """.formatted(fixtures.rootOf("acme")));

    StepVerifier.create(fileUnderTheRootBesideAShadow)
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
  void anItemNeverChangedWasModifiedByItsCreatorWhenItWasCreated() {
    Mono<List<String>> unchangedItem = namesOf("""
        select (modified_by = created_by and modified_at = created_at)::text from node where name = 'acme-child'
        """);

    StepVerifier.create(unchangedItem)
        .assertNext(answers -> assertThat(answers).containsExactly("true"))
        .verifyComplete();
  }

  @Test
  void anItemInsertedWithItsModifierKeepsIt() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner, modified_by, modified_at)
        values (1, %d, 1, 'imported.txt', 'seed', 'seed', 'editor', now() + interval '1 minute')
        """.formatted(acmeTop));

    Mono<List<String>> importedItem = namesOf("""
        select modified_by || ' ' || (modified_at > created_at)::text from node where name = 'imported.txt'
        """);

    StepVerifier.create(importedItem)
        .assertNext(answers -> assertThat(answers).containsExactly("editor true"))
        .verifyComplete();
  }

  @Test
  void theRootFolderHasNoModifier() {
    Mono<List<String>> rootModifiers = namesOf("""
        select coalesce(modified_by, '-') from node where parent_id is null order by company_id
        """);

    StepVerifier.create(rootModifiers)
        .assertNext(modifiers -> assertThat(modifiers).containsExactly("-", "-"))
        .verifyComplete();
  }

  @Test
  void onlyTheRootFolderHasNoModifier() {
    StepVerifier.create(statement("update node set modified_by = null where name = 'acme-child'"))
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void aFolderHasMediaKindZeroAndAFileLeftWithoutOneIsOther() {
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 1, 'unknown.bin', 'seed', 'seed')
        """.formatted(acmeTop));

    Mono<List<String>> mediaKinds = namesOf("""
        select name || ' ' || media_kind from node where name in ('acme-child', 'unknown.bin') order by name
        """);

    StepVerifier.create(mediaKinds)
        .assertNext(kinds -> assertThat(kinds).containsExactly("acme-child 0", "unknown.bin 4"))
        .verifyComplete();
  }

  @Test
  void onlyAFolderHasMediaKindZero() {
    Mono<Void> fileOfKindZero = statement("""
        insert into node (company_id, parent_id, kind_rank, name, media_kind, created_by, owner)
        values (1, %d, 1, 'zero.bin', 0, 'seed', 'seed')
        """.formatted(acmeTop));
    Mono<Void> folderOfAFileKind = statement("update node set media_kind = 3 where name = 'acme-child'");

    StepVerifier.create(fileOfKindZero)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
    StepVerifier.create(folderOfAFileKind)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void aContentTypeIsStoredInLowerCase() {
    Mono<Void> upperCaseType = statement("""
        insert into node (company_id, parent_id, kind_rank, name, media_kind, content_type, created_by, owner)
        values (1, %d, 1, 'upper.png', 3, 'Image/PNG', 'seed', 'seed')
        """.formatted(acmeTop));

    StepVerifier.create(upperCaseType)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void aContentTypeIsStoredAsTheBareMediaTypeWithoutParameters() {
    Mono<Void> typeWithParameters = statement("""
        insert into node (company_id, parent_id, kind_rank, name, media_kind, content_type, created_by, owner)
        values (1, %d, 1, 'charset.txt', 5, 'text/plain; charset=utf-8', 'seed', 'seed')
        """.formatted(acmeTop));

    StepVerifier.create(typeWithParameters)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void anItemsUserMetadataIsAnEmptyMapUntilSet() {
    Mono<List<String>> metadata = namesOf("select user_metadata::text from node where name = 'acme-child'");

    StepVerifier.create(metadata)
        .assertNext(maps -> assertThat(maps).containsExactly("{}"))
        .verifyComplete();
  }

  @Test
  void userMetadataHoldsUpToTwentyPairsOfStrings() {
    StepVerifier.create(metadataSetTo("jsonb_build_object('project', 'apollo', 'empty', '')"))
        .verifyComplete();
    StepVerifier.create(metadataSetTo(pairsNumberedTo(20)))
        .verifyComplete();
  }

  static Stream<Arguments> metadataOutsideItsShape() {
    return Stream.of(
        Arguments.of("a nested value", "'{\"project\": {\"name\": \"apollo\"}}'::jsonb"),
        Arguments.of("a number", "'{\"count\": 3}'::jsonb"),
        Arguments.of("a null", "'{\"project\": null}'::jsonb"),
        Arguments.of("an array", "'[\"apollo\"]'::jsonb"),
        Arguments.of("twenty-one pairs", pairsNumberedTo(21)),
        Arguments.of("an empty key", "jsonb_build_object('', 'apollo')"),
        Arguments.of("a key of 129 characters", "jsonb_build_object(repeat('k', 129), 'apollo')"),
        Arguments.of("a key holding a colon", "jsonb_build_object('project:name', 'apollo')"),
        Arguments.of("a value of 257 characters", "jsonb_build_object('project', repeat('v', 257))"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("metadataOutsideItsShape")
  void userMetadataOutsideItsShapeIsRefused(String description, String metadataExpression) {
    StepVerifier.create(metadataSetTo(metadataExpression))
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  private Mono<Void> metadataSetTo(String metadataExpression) {
    return statement("update node set user_metadata = " + metadataExpression + " where name = 'acme-child'");
  }

  private static String pairsNumberedTo(int pairCount) {
    return "(select jsonb_object_agg('key-' || pair, 'value') from generate_series(1, " + pairCount + ") pair)";
  }

  @Test
  void aMediaKindIsOneOfTheSixKindsOrAFolder() {
    Mono<Void> seventhKind = statement("""
        insert into node (company_id, parent_id, kind_rank, name, media_kind, created_by, owner)
        values (1, %d, 1, 'seventh.bin', 7, 'seed', 'seed')
        """.formatted(acmeTop));

    StepVerifier.create(seventhKind)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
  }

  @Test
  void anItemIsNotModifiedBeforeItWasCreated() {
    Mono<Void> modifiedTooEarly = statement("""
        update node set modified_at = created_at - interval '1 second' where name = 'acme-child'
        """);

    StepVerifier.create(modifiedTooEarly)
        .expectErrorSatisfies(refusedWith(CHECK_VIOLATION))
        .verify();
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
  @DisplayName("every table with a company column has row security, enabled and not forced, but the three read "
      + "before a request's company is set")
  void everyTenantScopedTableHasRowSecurityEnabledAndNotForced() {
    Mono<List<String>> companyTables = namesOf("""
        select n.nspname || '.' || c.relname || ' ' || c.relrowsecurity || ' ' || c.relforcerowsecurity
        from pg_class c
        join pg_namespace n on n.oid = c.relnamespace
        join pg_attribute a on a.attrelid = c.oid and a.attname = 'company_id' and not a.attisdropped
        where n.nspname in ('public', 'acl', 'audit') and c.relkind in ('r', 'p') and not c.relispartition
        """);

    StepVerifier.create(companyTables)
        .assertNext(tables -> assertThat(tables).containsExactlyInAnyOrder(
            "acl.access_policy true false",
            "audit.record true false",
            "public.blob true false",
            "public.company_storage true false",
            "public.item_tag true false",
            "public.node true false",
            "public.operation true false",
            "public.rendition true false",
            "public.tag true false",
            "public.user_storage true false",
            "public.version true false",
            "public.company false false",
            "public.app_user false false",
            "public.inactive_user false false"))
        .verifyComplete();
  }

  @Test
  @DisplayName("every table with row security has one policy, for all commands, reading and writing its company only")
  void everyRowPolicyLimitsReadsAndWritesToTheTransactionsCompany() {
    String companyOfTheTransaction =
        "(company_id = (NULLIF(current_setting('workspace.company_id'::text, true), ''::text))::bigint)";
    String limitedToTheCompany = String.join(
        " | ", "ALL", "{public}", companyOfTheTransaction, companyOfTheTransaction);

    Mono<List<String>> rowPolicies = namesOf("""
        select concat_ws(' | ', n.nspname || '.' || c.relname, p.cmd, p.roles::text, p.qual, p.with_check)
        from pg_class c
        join pg_namespace n on n.oid = c.relnamespace
        left join pg_policies p on p.schemaname = n.nspname and p.tablename = c.relname
        where n.nspname in ('public', 'acl', 'audit') and c.relrowsecurity
        """);

    StepVerifier.create(rowPolicies)
        .assertNext(policies -> assertThat(policies).containsExactlyInAnyOrder(
            "acl.access_policy | " + limitedToTheCompany,
            "audit.record | " + limitedToTheCompany,
            "public.blob | " + limitedToTheCompany,
            "public.company_storage | " + limitedToTheCompany,
            "public.item_tag | " + limitedToTheCompany,
            "public.node | " + limitedToTheCompany,
            "public.operation | " + limitedToTheCompany,
            "public.rendition | " + limitedToTheCompany,
            "public.tag | " + limitedToTheCompany,
            "public.user_storage | " + limitedToTheCompany,
            "public.version | " + limitedToTheCompany))
        .verifyComplete();
  }

  @Test
  @DisplayName("a month of the audit trail has no row security of its own, so the application may touch none directly")
  void theApplicationHoldsNoPrivilegeOnAMonthOfTheAuditTrail() {
    Mono<List<String>> protectionOfTheMonths = namesOf("""
        select distinct format(
          'row security %%s, application %%s', month.relrowsecurity,
          has_table_privilege('%s', month.oid,
                              'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN'))
        from pg_inherits
        join pg_class month on month.oid = pg_inherits.inhrelid
        where pg_inherits.inhparent = 'audit.record'::regclass
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(protectionOfTheMonths)
        .assertNext(months -> assertThat(months).containsExactly("row security f, application f"))
        .verifyComplete();
  }

  @Test
  void everyViewInTheAclSchemaRunsWithTheCallersRights() {
    Mono<List<String>> definerViews = namesOf("""
        select c.relname
        from pg_class c
        join pg_namespace n on n.oid = c.relnamespace
        where n.nspname = 'acl' and c.relkind = 'v'
          and not coalesce('security_invoker=true' = any(c.reloptions), false)
        """);

    StepVerifier.create(definerViews)
        .assertNext(views -> assertThat(views).isEmpty())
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
  @DisplayName("node holds exactly these indexes: each one slows every write, so adding one means updating this list")
  void theNodeTableHoldsExactlyItsCountedIndexes() {
    Mono<List<String>> nodeIndexes = namesOf("""
        select indexname from pg_indexes where schemaname = 'public' and tablename = 'node' order by indexname
        """);

    StepVerifier.create(nodeIndexes)
        .assertNext(indexes -> assertThat(indexes).containsExactly(
            "node_company_id_node_id_key",
            "node_company_id_node_id_kind_rank_key",
            "node_listing",
            "node_listing_by_modified",
            "node_listing_by_modified_descending",
            "node_listing_by_modified_descending_name_descending",
            "node_listing_by_modified_name_descending",
            "node_listing_by_name_descending",
            "node_listing_by_size",
            "node_listing_by_size_descending",
            "node_listing_by_size_descending_name_descending",
            "node_listing_by_size_name_descending",
            "node_listing_by_type",
            "node_listing_by_type_descending",
            "node_listing_by_type_descending_name_descending",
            "node_listing_by_type_name_descending",
            "node_live_name",
            "node_one_root",
            "node_pkey",
            "node_trashed"))
        .verifyComplete();
  }

  @Test
  @DisplayName("audit.record holds exactly these indexes: every change of every company writes to each of them")
  void theAuditTrailHoldsExactlyItsCountedIndexes() {
    Mono<List<String>> auditIndexes = namesOf("""
        select indexname from pg_indexes where schemaname = 'audit' and tablename = 'record' order by indexname
        """);

    StepVerifier.create(auditIndexes)
        .assertNext(indexes -> assertThat(indexes).containsExactly(
            "record_by_transaction",
            "record_newest_first",
            "record_of_actor",
            "record_of_affected_user",
            "record_of_item",
            "record_pkey",
            "record_refused"))
        .verifyComplete();
  }

  @Test
  @DisplayName("no index on a row-secured table holds an expression: the application role's plans could not use one")
  void noIndexOnARowSecuredTableHoldsAnExpression() {
    Mono<List<String>> expressionIndexes = namesOf("""
        select index_class.relname
        from pg_index index_entry
        join pg_class index_class on index_class.oid = index_entry.indexrelid
        join pg_class indexed_table on indexed_table.oid = index_entry.indrelid
        where indexed_table.relrowsecurity and index_entry.indexprs is not null
        """);

    StepVerifier.create(expressionIndexes)
        .assertNext(indexes -> assertThat(indexes).isEmpty())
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
            .hasSize(11)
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

package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.TestDatabase.APPLICATION_ROLE;
import static io.github.vadimbabich.workspace.support.SqlStates.INSUFFICIENT_PRIVILEGE;
import static io.github.vadimbabich.workspace.support.SqlStates.refusedWith;
import static io.github.vadimbabich.workspace.support.TestDatabase.MIGRATION_ROLE;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
class DatabaseRolesIT {

  @Autowired
  DatabaseClient applicationDatabase;

  @Autowired
  FixtureDatabase fixtures;

  @Test
  void theApplicationConnectsAsTheApplicationRole() {
    StepVerifier.create(currentUser())
        .expectNext(APPLICATION_ROLE)
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {APPLICATION_ROLE, MIGRATION_ROLE})
  void neitherRoleHoldsAnAdministrativeAttribute(String roleName) {
    Mono<Boolean> administrative = flagOf("""
        select rolsuper or rolcreaterole or rolcreatedb or rolbypassrls from pg_roles where rolname = '%s'
        """.formatted(roleName));

    StepVerifier.create(administrative)
        .expectNext(false)
        .verifyComplete();
  }

  @Test
  void theApplicationsConnectionDoesNotOwnTheDatabase() {
    Mono<Boolean> ownedByAnotherRole = flagOf("""
        select pg_get_userbyid(datdba) <> current_user from pg_database where datname = current_database()
        """);

    StepVerifier.create(ownedByAnotherRole)
        .expectNext(true)
        .verifyComplete();
  }

  @Test
  void theMigrationRoleOwnsTheMigratedTables() {
    Mono<List<String>> ownedByTheMigrationRole = relationNamesOf("""
        select c.relname
        from pg_class c join pg_namespace n on n.oid = c.relnamespace
        where n.nspname = 'public' and c.relkind = 'r' and pg_get_userbyid(c.relowner) = '%s'
        """.formatted(MIGRATION_ROLE));

    StepVerifier.create(ownedByTheMigrationRole)
        .assertNext(tableNames -> assertThat(tableNames).contains("flyway_schema_history", "node"))
        .verifyComplete();
  }

  @Test
  void noOtherRoleOwnsATableOrSequence() {
    Mono<List<String>> ownedByAnotherRole = relationNamesOf("""
        select c.relname
        from pg_class c join pg_namespace n on n.oid = c.relnamespace
        where n.nspname in ('public', 'acl', 'audit') and c.relkind in ('r', 'p', 'S')
          and pg_get_userbyid(c.relowner) <> '%s'
        """.formatted(MIGRATION_ROLE));

    StepVerifier.create(ownedByAnotherRole)
        .assertNext(relationNames -> assertThat(relationNames).isEmpty())
        .verifyComplete();
  }

  @Test
  void theMigrationRoleMayCreateInTheDatabaseAndThePublicSchema() {
    Mono<Boolean> mayCreate = flagOf("""
        select has_database_privilege('%1$s', current_database(), 'CREATE')
          and has_schema_privilege('%1$s', 'public', 'CREATE, USAGE')
        """.formatted(MIGRATION_ROLE));

    StepVerifier.create(mayCreate)
        .expectNext(true)
        .verifyComplete();
  }

  @Test
  void theApplicationRoleMayUseButNotCreateInThePublicSchema() {
    Mono<Boolean> usesWithoutCreating = flagOf("""
        select has_schema_privilege('%1$s', 'public', 'USAGE')
          and not has_schema_privilege('%1$s', 'public', 'CREATE')
          and not has_database_privilege('%1$s', current_database(), 'CREATE')
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(usesWithoutCreating)
        .expectNext(true)
        .verifyComplete();
  }

  @Test
  void theApplicationRoleHoldsExactlyTheTablePrivilegesTheMigrationsGrant() {
    Mono<List<String>> tablePrivileges = relationNamesOf("""
        select table_schema || '.' || table_name || ' ' || privilege_type
        from information_schema.role_table_grants
        where grantee = '%s'
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(tablePrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "acl.access_policy DELETE",
            "acl.access_policy SELECT",
            "acl.caller SELECT",
            "acl.folder_branch SELECT",
            "acl.hand_over_permission SELECT",
            "acl.move_permission SELECT",
            "acl.node_permission SELECT",
            "acl.removal_permission SELECT",
            "acl.restore_permission SELECT",
            "acl.root_permission SELECT",
            "acl.shared_permission SELECT",
            "acl.subtree_permission SELECT",
            "acl.trash_permission SELECT",
            "audit.record SELECT",
            "public.app_user INSERT",
            "public.app_user SELECT",
            "public.app_user UPDATE",
            "public.blob DELETE",
            "public.blob SELECT",
            "public.company SELECT",
            "public.company_storage SELECT",
            "public.company_storage_figures SELECT",
            "public.company_trash_age SELECT",
            "public.company_with_pending_operation SELECT",
            "public.company_with_pending_rendition SELECT",
            "public.company_with_unused_blob SELECT",
            "public.current_rendition SELECT",
            "public.folder_height SELECT",
            "public.inactive_user DELETE",
            "public.inactive_user SELECT",
            "public.item_tag DELETE",
            "public.item_tag SELECT",
            "public.node SELECT",
            "public.node_depth SELECT",
            "public.operation DELETE",
            "public.operation SELECT",
            "public.purgeable_item DELETE",
            "public.purgeable_item SELECT",
            "public.referenced_storage_key SELECT",
            "public.rendition SELECT",
            "public.storage_default SELECT",
            "public.tag SELECT",
            "public.trashed_usage SELECT",
            "public.unused_blob SELECT",
            "public.user_storage SELECT",
            "public.version SELECT"))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application writes an operation's columns one by one: it sets no id and no time of acceptance")
  void theApplicationRoleWritesOnlyTheGrantedColumnsOfAnOperation() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'public' and table_name = 'operation'
          and privilege_type not in ('SELECT', 'DELETE')
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "INSERT company_id",
            "INSERT created_by",
            "INSERT item_id",
            "INSERT item_trashed_at",
            "INSERT kind",
            "INSERT state",
            "UPDATE finished_at",
            "UPDATE problem_code",
            "UPDATE state"))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application writes a policy's columns one by one: no id, no time, and of a set policy only its level")
  void theApplicationRoleWritesOnlyTheGrantedColumnsOfAPolicy() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'acl' and table_name = 'access_policy'
          and privilege_type not in ('SELECT', 'DELETE')
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "INSERT attributes",
            "INSERT company_id",
            "INSERT level",
            "INSERT node_id",
            "INSERT set_by",
            "UPDATE level",
            "UPDATE set_by"))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application adds a version without id or time, and changes none")
  void theApplicationRoleWritesOnlyTheGrantedColumnsOfAVersion() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'public' and table_name = 'version' and privilege_type <> 'SELECT'
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "INSERT author",
            "INSERT blob_id",
            "INSERT company_id",
            "INSERT content_type",
            "INSERT kind_rank",
            "INSERT media_kind",
            "INSERT node_id",
            "INSERT size_bytes"))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application records a blob once, and neither changes one nor marks it released")
  void theApplicationRoleWritesOnlyTheGrantedColumnsOfABlob() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'public' and table_name = 'blob'
          and privilege_type not in ('SELECT', 'DELETE')
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "INSERT company_id",
            "INSERT sha256",
            "INSERT storage_key",
            "INSERT stored_etag"))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application reports how a rendition came out, and neither adds nor removes one")
  void theApplicationRoleWritesOnlyTheOutcomeOfARendition() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'public' and table_name = 'rendition' and privilege_type <> 'SELECT'
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "UPDATE attempts",
            "UPDATE blob_id",
            "UPDATE height",
            "UPDATE queued_at",
            "UPDATE status",
            "UPDATE width"))
        .verifyComplete();
  }

  @Test
  @DisplayName("the application writes a storage limit and who set it: never the bytes used, never the time")
  void theApplicationRoleWritesOnlyTheLimitOfAStorageCounter() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select table_name || ' ' || privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'public'
          and table_name in ('storage_default', 'company_storage', 'user_storage')
          and privilege_type <> 'SELECT'
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "company_storage INSERT changed_by",
            "company_storage INSERT company_id",
            "company_storage INSERT limit_bytes",
            "company_storage UPDATE changed_by",
            "company_storage UPDATE limit_bytes",
            "user_storage INSERT changed_by",
            "user_storage INSERT company_id",
            "user_storage INSERT limit_bytes",
            "user_storage INSERT sub",
            "user_storage UPDATE changed_by",
            "user_storage UPDATE limit_bytes"))
        .verifyComplete();
  }

  @Test
  @DisplayName("of the functions that count stored bytes the application may call the repair only, and nobody else any")
  void onlyTheRepairOfTheStorageCountersIsOpenToTheApplication() {
    Mono<List<String>> executors = relationNamesOf("""
        select format('%%s, public %%s, application %%s', proname,
                      has_function_privilege('public', oid, 'EXECUTE'), has_function_privilege('%s', oid, 'EXECUTE'))
        from pg_proc
        where proname in ('version_is_charged', 'versions_are_released', 'release_storage', 'repair_storage_counters',
                          'purge_item_with_all_below')
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(executors)
        .assertNext(functions -> assertThat(functions).containsExactly(
            "purge_item_with_all_below, public f, application f",
            "release_storage, public f, application f",
            "repair_storage_counters, public f, application t",
            "version_is_charged, public f, application f",
            "versions_are_released, public f, application f"))
        .verifyComplete();
  }

  @Test
  @DisplayName("of the functions of the audit trail the application may call the named ones only, and nobody else any")
  void onlyTheNamedFunctionsOfTheAuditTrailAreOpenToTheApplication() {
    Mono<List<String>> executors = relationNamesOf("""
        select format('%%s, public %%s, application %%s', proname,
                      has_function_privilege('public', oid, 'EXECUTE'), has_function_privilege('%s', oid, 'EXECUTE'))
        from pg_proc
        where pronamespace = 'audit'::regnamespace
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(executors)
        .assertNext(functions -> assertThat(functions).containsExactly(
            "actor, public f, application f",
            "column_changes, public f, application f",
            "create_next_missing_month, public f, application t",
            "drop_oldest_month_before, public f, application t",
            "existing_months, public f, application f",
            "months_ahead, public f, application t",
            "record_item_changes, public f, application f",
            "record_policy_changes, public f, application f",
            "record_read, public f, application t",
            "record_refusal, public f, application t",
            "record_storage_limit_change, public f, application f",
            "record_tag_changes, public f, application f",
            "record_truncation, public f, application f",
            "record_user_status_changes, public f, application f",
            "record_version_changes, public f, application f",
            "request_id, public f, application f"))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "version_is_charged", "versions_are_released", "purge_item_with_all_below",
      "audit.record_item_changes", "audit.record_policy_changes", "audit.record_tag_changes",
      "audit.record_version_changes", "audit.record_storage_limit_change", "audit.record_user_status_changes",
      "audit.record_truncation"})
  @DisplayName("the application cannot feed made-up rows to a function that charges, releases, purges or records")
  void theApplicationRoleCannotNameAFunctionOfTheOwnerInATriggerOfItsOwn(String triggerFunction) {
    Mono<Void> triggerOnATableOfItsOwn = applicationDatabase.sql("""
            do $$
            begin
              create temporary table forged (company_id bigint, node_id bigint, trashed_at timestamptz) on commit drop;
              create trigger forged after delete on forged for each row execute function %s();
            end
            $$
            """.formatted(triggerFunction))
        .then();

    StepVerifier.create(triggerOnATableOfItsOwn)
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  @Test
  @DisplayName("the application writes an item's columns one by one: none the database fills, and never its creator")
  void theApplicationRoleWritesOnlyTheGrantedColumnsOfAnItem() {
    Mono<List<String>> columnPrivileges = relationNamesOf("""
        select privilege_type || ' ' || column_name
        from information_schema.column_privileges
        where grantee = '%s' and table_schema = 'public' and table_name = 'node' and privilege_type <> 'SELECT'
        order by 1
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(columnPrivileges)
        .assertNext(privileges -> assertThat(privileges).containsExactly(
            "INSERT company_id",
            "INSERT content_type",
            "INSERT created_by",
            "INSERT kind_rank",
            "INSERT media_kind",
            "INSERT name",
            "INSERT owner",
            "INSERT parent_id",
            "INSERT size_bytes",
            "INSERT user_metadata",
            "UPDATE deleted_at",
            "UPDATE modified_by",
            "UPDATE name",
            "UPDATE owner",
            "UPDATE parent_id"))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"acl", "audit"})
  void theApplicationRoleMayUseButNotCreateInTheSchema(String schema) {
    Mono<Boolean> usesWithoutCreating = flagOf("""
        select has_schema_privilege('%1$s', '%2$s', 'USAGE') and not has_schema_privilege('%1$s', '%2$s', 'CREATE')
        """.formatted(APPLICATION_ROLE, schema));

    StepVerifier.create(usesWithoutCreating)
        .expectNext(true)
        .verifyComplete();
  }

  @Test
  void theApplicationRoleHoldsNoSequencePrivilege() {
    Mono<Boolean> holdsAny = flagOf("""
        select coalesce(bool_or(has_sequence_privilege('%s', c.oid, 'USAGE, SELECT, UPDATE')), false)
        from pg_class c join pg_namespace n on n.oid = c.relnamespace
        where n.nspname in ('public', 'acl') and c.relkind = 'S'
        """.formatted(APPLICATION_ROLE));

    StepVerifier.create(holdsAny)
        .expectNext(false)
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "alter table node add column probe integer",
      "drop table node",
      "alter table node disable trigger all",
      "truncate node",
      "select count(*) from flyway_schema_history",
      "insert into audit.record (actor, subject, action) values ('forged', 'item', 'truncate')",
      "update audit.record set actor = 'forged'",
      "delete from audit.record",
      "select audit.actor()",
      "update storage_default set user_bytes = 0",
      "update company_storage set used_bytes = 0",
      "update user_storage set used_bytes = 0",
      "delete from company_storage",
      "delete from user_storage",
      "select version_is_charged()",
      "select release_storage(1, '{}')"
  })
  void theApplicationRoleIsRefused(String statement) {
    StepVerifier.create(applicationDatabase.sql(statement).then())
        .expectErrorSatisfies(refusedWith(INSUFFICIENT_PRIVILEGE))
        .verify();
  }

  @Test
  void fixturesResetTablesThroughTheMigrationRole() {
    StepVerifier.create(fixtures.deleteAllRows())
        .verifyComplete();
  }

  private Mono<String> currentUser() {
    return applicationDatabase.sql("select current_user")
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .one();
  }

  private Mono<List<String>> relationNamesOf(String query) {
    return applicationDatabase.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, String.class)))
        .all()
        .collectList();
  }

  private Mono<Boolean> flagOf(String query) {
    return applicationDatabase.sql(query)
        .map(row -> Objects.requireNonNull(row.get(0, Boolean.class)))
        .one();
  }
}

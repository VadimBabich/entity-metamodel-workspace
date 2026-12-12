package io.github.vadimbabich.workspace.access;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Readable;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("Tenant row security")
class TenantRowSecurityIT {

  private static final String COMPANY_SETTING = "workspace.company_id";
  private static final String ACCEPTED_BY_THE_POLICY = "the insert was accepted";

  // The application role may not insert a policy, so the owner is bound by forcing the policy, for this statement only:
  // the error that ends the block rolls the force back with the row. The ids are read before the force; read after,
  // the other company's root would be invisible and the insert would write nothing and prove nothing.
  private static final String INSERT_UNDER_THE_FORCED_POLICY = """
      do $$
      declare
        writer_company bigint := (select company_id from company where alias = 'acme');
        target_company bigint := (select company_id from company where alias = '%s');
        target_root bigint := (select node_id from node where company_id = target_company and parent_id is null);
      begin
        alter table %s force row level security;
        perform set_config('workspace.company_id', writer_company::text, true);
        %s;
        raise exception '%s';
      end
      $$
      """;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  @BeforeEach
  void seedTwoCompaniesWithTheirDefaults() {
    fixtures.deleteAllRows().block();
    fixtures.run("insert into company (alias, name) values ('acme', 'Acme'), ('globex', 'Globex')");
    fixtures.writeDefaultPolicy("acme");
    fixtures.writeDefaultPolicy("globex");
  }

  @ParameterizedTest
  @ValueSource(strings = {"node", "acl.access_policy", "acl.node_permission", "acl.caller"})
  void withoutACompanySettingTheApplicationRoleReadsNoRow(String relation) {
    StepVerifier.create(rowCountOf(relation, Map.of()))
        .expectNext(0L)
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"node", "acl.access_policy"})
  @DisplayName("an empty company setting, as a pooled connection carries after a caller's transaction, reads no row")
  void anEmptyCompanySettingReadsNoRowAndRaisesNoError(String table) {
    StepVerifier.create(rowCountOf(table, Map.of(COMPANY_SETTING, "")))
        .expectNext(0L)
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"node", "acl.access_policy"})
  void aCompanySettingShowsThatCompanysRowsOnly(String table) {
    long acme = acmeCompanyId();
    Map<String, String> acmeSetting = Map.of(COMPANY_SETTING, String.valueOf(acme));
    String companiesRead = "select distinct company_id from " + table;

    StepVerifier.create(callers.readWithSettings(acmeSetting, companiesRead, TenantRowSecurityIT::longIn).collectList())
        .assertNext(companyIds -> assertThat(companyIds).containsExactly(acme))
        .verifyComplete();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("insertsIntoTenantTables")
  void anInsertForAnotherCompanyIsRefusedByTheRowPolicy(String table, String insert) {
    String refusal = "new row violates row-level security policy for table \"" + unqualified(table) + "\"";

    StepVerifier.create(insertByAcmeUnderTheForcedPolicy("globex", table, insert))
        .expectErrorSatisfies(error -> assertThat(error).hasMessageContaining(refusal))
        .verify();

    assertNothingWasWrittenAndTheForceRolledBack(table);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("insertsIntoTenantTables")
  void anInsertForTheTransactionsOwnCompanyPassesTheRowPolicy(String table, String insert) {
    StepVerifier.create(insertByAcmeUnderTheForcedPolicy("acme", table, insert))
        .expectErrorSatisfies(error -> assertThat(error).hasMessageContaining(ACCEPTED_BY_THE_POLICY))
        .verify();

    assertNothingWasWrittenAndTheForceRolledBack(table);
  }

  static Stream<Arguments> insertsIntoTenantTables() {
    return Stream.of(
        Arguments.of("node", """
            insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
            values (target_company, target_root, 0, 'written', 'sub-writer', 'sub-writer')"""),
        Arguments.of("acl.access_policy", """
            insert into acl.access_policy (company_id, node_id, attributes, level, set_by)
            values (target_company, target_root, '{"department": "written"}', 2, 'sub-writer')"""));
  }

  private Mono<Void> insertByAcmeUnderTheForcedPolicy(String targetCompany, String table, String insert) {
    String block = INSERT_UNDER_THE_FORCED_POLICY.formatted(targetCompany, table, insert, ACCEPTED_BY_THE_POLICY);

    return fixtures.sql(block).then();
  }

  private void assertNothingWasWrittenAndTheForceRolledBack(String table) {
    Long writtenRows = fixtures.sql("""
            select (select count(*) from node where name = 'written')
                 + (select count(*) from acl.access_policy where attributes ->> 'department' = 'written')
            """)
        .map(TenantRowSecurityIT::longIn)
        .one()
        .block();
    Boolean forced = fixtures.sql("select relforcerowsecurity from pg_class where oid = :table::regclass")
        .bind("table", table)
        .map(row -> Objects.requireNonNull(row.get(0, Boolean.class)))
        .one()
        .block();

    assertThat(writtenRows).isZero();
    assertThat(forced).isFalse();
  }

  private static String unqualified(String table) {
    return table.substring(table.indexOf('.') + 1);
  }

  private Mono<Long> rowCountOf(String relation, Map<String, String> settings) {
    return callers.readWithSettings(settings, "select count(*) from " + relation, TenantRowSecurityIT::longIn)
        .single();
  }

  private long acmeCompanyId() {
    Long companyId = fixtures.sql("select company_id from company where alias = 'acme'")
        .map(TenantRowSecurityIT::longIn)
        .one()
        .block();

    return Objects.requireNonNull(companyId);
  }

  private static Long longIn(Readable row) {
    return Objects.requireNonNull(row.get(0, Long.class));
  }
}

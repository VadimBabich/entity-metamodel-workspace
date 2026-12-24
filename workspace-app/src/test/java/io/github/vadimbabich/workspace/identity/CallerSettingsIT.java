package io.github.vadimbabich.workspace.identity;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

@WorkspaceIntegrationTest
@DisplayName("Caller settings of a transaction")
class CallerSettingsIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String AWKWARD_SUB = "sub-with-\"quote\"-\\backslash-{brace}";
  private static final String READ_SETTINGS = """
      select coalesce(current_setting('workspace.caller', true), '') as caller,
             coalesce(current_setting('workspace.company_id', true), '') as company_id,
             coalesce(current_setting('workspace.attributes', true), '') as attributes,
             coalesce(current_setting('workspace.role_level', true), '') as role_level,
             coalesce(current_setting('workspace.stands_in', true), '') as stands_in
      """;

  @Autowired
  DatabaseClient database;

  @Autowired
  ReactiveTransactionManager transactions;

  @Test
  void aResolvedCallersSettingsArriveUnchangedInTheTransaction() {
    Caller caller = new Caller(7, 11, AWKWARD_SUB);
    Authentication callerAuthentication = callerAuthentication(caller, "list", "read");

    StepVerifier.create(settingsInATransactionAs(callerAuthentication))
        .assertNext(settings -> {
          assertThat(settings).containsEntry("caller", AWKWARD_SUB).containsEntry("company_id", "7");
          assertThat(JSON.readTree(settings.get("attributes")).propertyNames()).containsExactly("sub");
          assertThat(JSON.readTree(settings.get("attributes")).path("sub").asString()).isEqualTo(AWKWARD_SUB);
          assertThat(settings).containsEntry("role_level", "2").containsEntry("stands_in", "false");
        })
        .verifyComplete();
  }

  @Test
  void aCallerWithoutAnApiRoleHasRoleLevelZero() {
    Caller caller = new Caller(7, 11, "sub-alice");

    StepVerifier.create(settingsInATransactionAs(callerAuthentication(caller)))
        .assertNext(settings -> assertThat(settings).containsEntry("role_level", "0"))
        .verifyComplete();
  }

  @Test
  void aCallerHoldingTheStandInRoleStandsIn() {
    Caller caller = new Caller(7, 11, "sub-alice");

    StepVerifier.create(settingsInATransactionAs(callerAuthentication(caller, "list", "stand-in")))
        .assertNext(settings -> assertThat(settings).containsEntry("role_level", "1").containsEntry("stands_in", "true"))
        .verifyComplete();
  }

  @Test
  void anAuthenticationThatIsNotAResolvedCallerSetsNothing() {
    Authentication tokenOnly = new TestingAuthenticationToken("sub-alice", "credentials", "list");

    StepVerifier.create(settingsInATransactionAs(tokenOnly))
        .assertNext(settings -> assertThat(settings.values()).hasSize(5).allMatch(String::isEmpty))
        .verifyComplete();
  }

  @Test
  void aTransactionWithoutAnAuthenticationSetsNothing() {
    Mono<Map<String, String>> withoutAuthentication = readSettings()
        .as(TransactionalOperator.create(transactions)::transactional);

    StepVerifier.create(withoutAuthentication)
        .assertNext(settings -> assertThat(settings.values()).hasSize(5).allMatch(String::isEmpty))
        .verifyComplete();
  }

  @Test
  void theSettingsEndWithTheirTransaction() {
    Caller caller = new Caller(7, 11, "sub-alice");
    Mono<Map<String, String>> afterwards = settingsInATransactionAs(callerAuthentication(caller, "list"))
        .then(readSettings());

    StepVerifier.create(afterwards)
        .assertNext(settings -> assertThat(settings.values()).hasSize(5).allMatch(String::isEmpty))
        .verifyComplete();
  }

  private Mono<Map<String, String>> settingsInATransactionAs(Authentication authentication) {
    return readSettings()
        .as(TransactionalOperator.create(transactions)::transactional)
        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication));
  }

  private Mono<Map<String, String>> readSettings() {
    return database.sql(READ_SETTINGS)
        .map(row -> Map.of(
            "caller", String.valueOf(row.get("caller", String.class)),
            "company_id", String.valueOf(row.get("company_id", String.class)),
            "attributes", String.valueOf(row.get("attributes", String.class)),
            "role_level", String.valueOf(row.get("role_level", String.class)),
            "stands_in", String.valueOf(row.get("stands_in", String.class))))
        .one();
  }

  private static Authentication callerAuthentication(Caller caller, String... authorities) {
    Jwt token = Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject(caller.sub())
        .build();
    List<SimpleGrantedAuthority> grantedAuthorities = authoritiesOf(authorities);

    return new CallerAuthentication(caller, new JwtAuthenticationToken(token, grantedAuthorities));
  }

  private static List<SimpleGrantedAuthority> authoritiesOf(String... authorities) {
    List<SimpleGrantedAuthority> grantedAuthorities = new ArrayList<>();

    for (String authority : authorities) {
      grantedAuthorities.add(new SimpleGrantedAuthority(authority));
    }
    return List.copyOf(grantedAuthorities);
  }
}

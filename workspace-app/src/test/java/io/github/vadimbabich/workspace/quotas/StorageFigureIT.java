package io.github.vadimbabich.workspace.quotas;

import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;

import io.github.vadimbabich.workspace.domain.CompanyStorageFigures;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The figures of the storage gauges, read for every company at once")
class StorageFigureIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;
  private static final long COMPANY_DEFAULT = 10L << 30;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StorageFigureService figures;

  @BeforeEach
  void seedTwoCompanies() {
    fixtures.seedAcme();
    fixtures.insertGlobex();
  }

  @Test
  @DisplayName("a company without a row has used nothing and has the default")
  void aCompanyWithoutARowHasTheDefault() {
    fixtures.limitCompanyStorage(ACME_ID, 7_000);
    fixtures.run("update company_storage set used_bytes = 300");

    expectFigures(
        new CompanyStorageFigures(ACME_ID, 300, 7_000, 0),
        new CompanyStorageFigures(GLOBEX_ID, 0, COMPANY_DEFAULT, 0));
  }

  @ParameterizedTest(name = "{1} of {0} bytes used: {2} near the limit")
  @CsvSource({"1000, 900, 0", "1000, 901, 1", "1000, 1000, 1", "1000, 1001, 1", "0, 0, 1"})
  @DisplayName("a user is near the limit with less than 10% left, over it, and with a limit of 0")
  void aUserIsNearTheLimitWithLessThanATenthLeft(long limitBytes, long usedBytes, long usersNearLimit) {
    fixtures.limitUserStorage(ACME_ID, ALICE, limitBytes);
    fixtures.run("update user_storage set used_bytes = " + usedBytes);

    expectFigures(
        new CompanyStorageFigures(ACME_ID, 0, COMPANY_DEFAULT, usersNearLimit),
        new CompanyStorageFigures(GLOBEX_ID, 0, COMPANY_DEFAULT, 0));
  }

  @Test
  @DisplayName("a user is known by a user row or a counter, counts once, and has the default without a limit")
  void aUserIsKnownByAUserRowOrACounter() {
    fixtures.run("""
        insert into app_user (company_id, sub, username, display_name)
        values (1, '%s', 'alice', 'Alice'), (1, 'sub-carol', 'carol', 'Carol'), (2, '%s', 'alice', 'Alice')
        """.formatted(ALICE, ALICE));
    fixtures.limitUserStorage(ACME_ID, ALICE, 0);
    fixtures.run("insert into user_storage (company_id, sub, used_bytes) values (1, '%s', 1073741824)"
        .formatted(HEIDI));

    expectFigures(
        new CompanyStorageFigures(ACME_ID, 0, COMPANY_DEFAULT, 2),
        new CompanyStorageFigures(GLOBEX_ID, 0, COMPANY_DEFAULT, 0));
  }

  @Test
  @DisplayName("with a default of 0, a user who only has a user row is near the limit too")
  void withADefaultOfNothingAUserWithoutACounterIsNearTheLimit() {
    long defaultOfAUser = fixtures.longSelectedBy("select user_bytes from storage_default", Map.of());

    fixtures.run("""
        insert into app_user (company_id, sub, username, display_name) values (1, '%s', 'alice', 'Alice')
        """.formatted(ALICE));
    fixtures.run("update storage_default set user_bytes = 0");

    try {
      expectFigures(
          new CompanyStorageFigures(ACME_ID, 0, COMPANY_DEFAULT, 1),
          new CompanyStorageFigures(GLOBEX_ID, 0, COMPANY_DEFAULT, 0));
    } finally {
      fixtures.run("update storage_default set user_bytes = " + defaultOfAUser);
    }
  }

  private void expectFigures(CompanyStorageFigures... expected) {
    StepVerifier.create(figures.figuresOfEveryCompany())
        .expectNext(List.of(expected))
        .verifyComplete();
  }
}

package io.github.vadimbabich.workspace.quotas;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The daily repair of the storage counters")
class StorageRepairIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  StorageRepairSchedule schedule;

  @BeforeEach
  void seedAVersionInEachOfTwoCompanies() {
    fixtures.seedAcme();
    fixtures.insertGlobex();
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/shared'), (2, 'globex/shared')");
    storeAVersion(ACME_ID, ACME, 100);
    storeAVersion(GLOBEX_ID, GLOBEX, 50);
  }

  @Test
  @DisplayName("one run corrects the wrong counters of every company, tells each in a line, and keeps the limits")
  void oneRunCorrectsTheCountersOfEveryCompany() {
    fixtures.limitCompanyStorage(ACME_ID, 7_000);
    fixtures.run("update company_storage set used_bytes = 7 where company_id = 1");
    fixtures.run("update user_storage set used_bytes = 9 where company_id = 2");

    try (LogCapture log = LogCapture.open(StorageRepairSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.repairCounters()).verifyComplete();

      assertThat(log.events()).satisfiesExactly(
          ofTheCompany -> {
            assertCorrected(ofTheCompany, ACME_ID, 7, 100);
            assertThat(LogCapture.keysOf(ofTheCompany)).doesNotContain("user.id");
          },
          ofTheUser -> {
            assertCorrected(ofTheUser, GLOBEX_ID, 9, 50);
            assertThat(LogCapture.keyValueOf(ofTheUser, "user.id")).isEqualTo(ALICE);
          });
    }

    assertThat(fixtures.storageCountersThatDifferFromTheVersions()).isEmpty();
    assertThat(fixtures.rowsOf("company_storage where company_id = 1 and limit_bytes = 7000")).isOne();
  }

  private void storeAVersion(long companyId, String companyAlias, long sizeBytes) {
    long root = fixtures.rootOf(companyAlias);

    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%d, %d, 0, 'Plans', 'seed', 'seed')
        """.formatted(companyId, root));
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (%d, %d, 1, 'plan.txt', 'seed', 'seed')
        """.formatted(companyId, fixtures.idOf(companyAlias, "Plans")));
    fixtures.run(versionBy(ALICE, fixtures.idOf(companyAlias, "plan.txt"), sizeBytes));
  }

  private static void assertCorrected(ILoggingEvent line, long companyId, long recordedBytes, long actualBytes) {
    assertThat(line.getLevel()).isEqualTo(Level.WARN);
    assertThat(LogCapture.keyValueOf(line, "companyId")).isEqualTo(Long.toString(companyId));
    assertThat(LogCapture.keyValueOf(line, "recordedBytes")).isEqualTo(Long.toString(recordedBytes));
    assertThat(LogCapture.keyValueOf(line, "actualBytes")).isEqualTo(Long.toString(actualBytes));
  }
}

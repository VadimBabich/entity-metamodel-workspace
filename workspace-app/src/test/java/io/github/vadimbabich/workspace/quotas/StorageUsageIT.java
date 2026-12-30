package io.github.vadimbabich.workspace.quotas;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.versionBy;
import static io.github.vadimbabich.workspace.support.ListingRequests.COMPANY_USAGE;
import static io.github.vadimbabich.workspace.support.ListingRequests.OWN_USAGE;
import static io.github.vadimbabich.workspace.support.ListingRequests.USER_USAGE;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectRefusal;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR;
import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.HEIDI;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeAdministrator;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static io.github.vadimbabich.workspace.support.TestCallers.namedMemberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.StorageState;
import io.github.vadimbabich.workspace.contract.model.StorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsage;
import io.github.vadimbabich.workspace.contract.model.UserStorageUsagePage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("How much is stored, and how much may be")
class StorageUsageIT {

  private static final long ACME_ID = 1;
  private static final long GLOBEX_ID = 2;
  private static final long COMPANY_DEFAULT = 10L << 30;
  private static final long USER_DEFAULT = 1L << 30;
  private static final String BOB = "sub-bob";
  private static final String FEDERATED_SUBJECT = "f:5d3c0c1e-ldap:w.burke@example.org";

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long report;
  private long draft;

  @BeforeEach
  void seedTwoFilesInOneOfTwoCompanies() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    fixtures.insertChildren(projects, "kind_rank, name", "(1, 'report.txt'), (1, 'draft.txt')");
    report = fixtures.idOf(ACME, "report.txt");
    draft = fixtures.idOf(ACME, "draft.txt");
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy(GLOBEX);
    fixtures.run("insert into blob (company_id, storage_key) values (1, 'acme/shared')");
  }

  @Test
  @DisplayName("a company and a user without a row have used nothing and have the defaults: 10 GB and 1 GB")
  void withoutARowNothingIsUsedAndTheDefaultHolds() {
    assertThat(companyUsageOf(acmeAdministrator())).isEqualTo(unusedOf(COMPANY_DEFAULT));
    assertThat(ownUsageOf(alice())).isEqualTo(unusedOf(USER_DEFAULT));
    assertThat(fixtures.rowsOf("company_storage")).isZero();
    assertThat(fixtures.rowsOf("user_storage")).isZero();
  }

  @Test
  @DisplayName("each caller sees their own bytes, the administrator those of the whole company, the trash apart")
  void eachFigureCountsWhatItIsAbout() {
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.run(versionBy(HEIDI, report, 50));
    fixtures.run(versionBy(ALICE, draft, 20));
    fixtures.run(versionBy(HEIDI, draft, 4));
    fixtures.trash(draft);
    fixtures.limitUserStorage(ACME_ID, ALICE, 1_000);
    fixtures.limitCompanyStorage(ACME_ID, 2_000);

    assertThat(ownUsageOf(alice())).isEqualTo(new StorageUsage(1_000L, 320L, 680L, 20L, StorageState.NORMAL));
    assertThat(companyUsageOf(acmeAdministrator()))
        .isEqualTo(new StorageUsage(2_000L, 374L, 1_626L, 24L, StorageState.NORMAL));
  }

  @ParameterizedTest
  @CsvSource({
      "900, 100, NORMAL", "901, 99, NEARING", "990, 10, NEARING", "991, 9, CRITICAL", "999, 1, CRITICAL",
      "1000, 0, EXCEEDED"})
  void theStateFollowsWhatRemains(long usedBytes, long remainingBytes, StorageState state) {
    fixtures.run(versionBy(ALICE, report, usedBytes));
    fixtures.limitUserStorage(ACME_ID, ALICE, 1_000);

    assertThat(ownUsageOf(alice())).isEqualTo(new StorageUsage(1_000L, usedBytes, remainingBytes, 0L, state));
  }

  @Test
  void aLimitBelowTheUsageLeavesNothingRemaining() {
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.limitCompanyStorage(ACME_ID, 100);

    assertThat(companyUsageOf(acmeAdministrator()))
        .isEqualTo(new StorageUsage(100L, 300L, 0L, 0L, StorageState.EXCEEDED));
  }

  @Test
  @DisplayName("the list has every user with a row, those who store most first and equal ones by subject, in pages")
  void theListIsOrderedByUsedBytesThenSubject() {
    fixtures.run(versionBy(HEIDI, report, 50));
    fixtures.run(versionBy(BOB, report, 50));
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.limitUserStorage(ACME_ID, "sub-a-limit-only", 7);
    fixtures.run("insert into app_user (company_id, sub, username) values (1, 'sub-never-stored', 'never')");

    UserStorageUsagePage firstPage = userUsageAt("?size=3");
    UserStorageUsagePage secondPage = userUsageAt("?size=3&page=1");

    assertThat(subjectsOn(firstPage)).containsExactly(ALICE, BOB, HEIDI);
    assertThat(firstPage).returns(0, UserStorageUsagePage::getPage).returns(3, UserStorageUsagePage::getSize);
    assertThat(firstPage.getHasNext()).isTrue();
    assertThat(subjectsOn(secondPage)).containsExactly("sub-a-limit-only");
    assertThat(secondPage.getPage()).isOne();
    assertThat(secondPage.getHasNext()).isFalse();
  }

  @Test
  @DisplayName("each user of the list has their own limit or the default, and their own trash, read in one query")
  void eachUserOfTheListHasTheirOwnFigures() {
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.run(versionBy(ALICE, draft, 20));
    fixtures.run(versionBy(HEIDI, draft, 4));
    fixtures.run(versionBy(BOB, report, 1));
    fixtures.trash(draft);
    fixtures.limitUserStorage(ACME_ID, ALICE, 330);

    try (StatementLog statements = StatementLog.open()) {
      assertThat(usagesOn(userUsageAt(""))).containsExactly(
          new StorageUsage(330L, 320L, 10L, 20L, StorageState.NEARING),
          new StorageUsage(USER_DEFAULT, 4L, USER_DEFAULT - 4, 4L, StorageState.NORMAL),
          new StorageUsage(USER_DEFAULT, 1L, USER_DEFAULT - 1, 0L, StorageState.NORMAL));

      assertThat(statements.selectsOn("trashed_usage")).hasSize(1);
    }
  }

  @Test
  void anEmptyListIsAnEmptyPage() {
    UserStorageUsagePage page = userUsageAt("");

    assertThat(page.getItems()).isEmpty();
    assertThat(page.getHasNext()).isFalse();
  }

  @Test
  @DisplayName("a user is shown with their name once they used the service in the company, also when asked for alone")
  void aUserIsShownWithTheirName() {
    ownUsageOf(namedMemberOf(ACME, ALICE, "Alice Adams"));
    ownUsageOf(namedMemberOf(GLOBEX, HEIDI, "Heidi of Globex"));
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.run(versionBy(HEIDI, report, 50));

    assertThat(userUsageAt("").getItems())
        .extracting(listed -> listed.getUser().getDisplayName())
        .containsExactly("Alice Adams", null);
    assertThat(theOneUserAt(ALICE).getUser().getDisplayName()).isEqualTo("Alice Adams");
    assertThat(theOneUserAt(HEIDI).getUser().getDisplayName()).isNull();
  }

  @Test
  void oneSubjectWithARowIsThatUserAlone() {
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.run(versionBy(HEIDI, draft, 50));
    fixtures.trash(draft);

    UserStorageUsage listed = theOneUserAt(HEIDI);

    assertThat(listed.getUser().getSubject()).isEqualTo(HEIDI);
    assertThat(listed.getUsage())
        .isEqualTo(new StorageUsage(USER_DEFAULT, 50L, USER_DEFAULT - 50, 50L, StorageState.NORMAL));
  }

  @Test
  @DisplayName("one subject without a row has used nothing: a user who never stored, and one nobody knows")
  void oneSubjectWithoutARowHasUsedNothing() {
    ownUsageOf(namedMemberOf(ACME, ALICE, "Alice Adams"));

    assertThat(theOneUserAt(ALICE).getUsage()).isEqualTo(unusedOf(USER_DEFAULT));
    assertThat(theOneUserAt(ALICE).getUser().getDisplayName()).isEqualTo("Alice Adams");

    UserStorageUsage unknownUser = theOneUserAt(FEDERATED_SUBJECT);

    assertThat(unknownUser.getUsage()).isEqualTo(unusedOf(USER_DEFAULT));
    assertThat(unknownUser.getUser().getSubject()).isEqualTo(FEDERATED_SUBJECT);
    assertThat(unknownUser.getUser().getDisplayName()).isNull();
  }

  @Test
  void aLaterPageOfOneSubjectIsEmpty() {
    fixtures.run(versionBy(ALICE, report, 300));

    UserStorageUsagePage laterPage = userUsageAt("?page=1&subject=" + ALICE);

    assertThat(laterPage.getItems()).isEmpty();
    assertThat(laterPage.getPage()).isOne();
    assertThat(laterPage.getHasNext()).isFalse();
  }

  @Test
  @DisplayName("a person in two companies has figures in each, and no administrator sees the other company's")
  void twoCompaniesAreKeptApart() {
    fixtures.run(versionBy(ALICE, report, 300));
    fixtures.limitCompanyStorage(GLOBEX_ID, 5_000);
    fixtures.limitUserStorage(GLOBEX_ID, ALICE, 700);
    JwtMutator globexAdministrator = holdingOnly(memberOf(GLOBEX, ADMINISTRATOR), ADMINISTRATOR_ROLE);

    assertThat(ownUsageOf(memberOf(GLOBEX, ALICE))).isEqualTo(unusedOf(700));
    assertThat(companyUsageOf(globexAdministrator)).isEqualTo(unusedOf(5_000));
    assertThat(usagesOn(bodyAt(client, USER_USAGE, globexAdministrator, UserStorageUsagePage.class)))
        .containsExactly(unusedOf(700));
    assertThat(ownUsageOf(alice()).getUsedBytes()).isEqualTo(300);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      USER_USAGE + "?subjects=sub-alice", COMPANY_USAGE + "?subject=sub-alice", USER_USAGE + "?subject=",
      USER_USAGE + "?size=101", USER_USAGE + "?page=-1"})
  void aParameterThatIsUndeclaredOrOutOfBoundsIsRefused(String pathAndQuery) {
    expectRefusal(client, pathAndQuery, acmeAdministrator(), INVALID_REQUEST);
  }

  @Test
  void anUndeclaredParameterOfTheOwnFiguresIsRefused() {
    expectRefusal(client, OWN_USAGE + "?subject=sub-heidi", alice(), INVALID_REQUEST);
  }

  @ParameterizedTest
  @ValueSource(strings = {COMPANY_USAGE, USER_USAGE})
  @DisplayName("HEAD, which WebFlux serves with the GET handler, is open to the administrator's role alone as well")
  void aHeadRequestIsServedToTheAdministrator(String path) {
    client.mutateWith(acmeAdministrator()).head().uri(path).exchange().expectStatus().isOk();
  }

  private StorageUsage ownUsageOf(JwtMutator caller) {
    return bodyAt(client, OWN_USAGE, caller, StorageUsage.class);
  }

  private StorageUsage companyUsageOf(JwtMutator administrator) {
    return bodyAt(client, COMPANY_USAGE, administrator, StorageUsage.class);
  }

  private UserStorageUsagePage userUsageAt(String query) {
    return bodyAt(client, USER_USAGE + query, acmeAdministrator(), UserStorageUsagePage.class);
  }

  private UserStorageUsage theOneUserAt(String subject) {
    UserStorageUsagePage page = userUsageAt("?subject=" + subject);

    assertThat(page.getItems()).hasSize(1);
    assertThat(page.getHasNext()).isFalse();

    return page.getItems().getFirst();
  }

  private static StorageUsage unusedOf(long limitBytes) {
    return new StorageUsage(limitBytes, 0L, limitBytes, 0L, StorageState.NORMAL);
  }

  private static List<String> subjectsOn(UserStorageUsagePage page) {
    List<String> subjects = new ArrayList<>();

    for (UserStorageUsage listed : page.getItems()) {
      subjects.add(listed.getUser().getSubject());
    }

    return subjects;
  }

  private static List<StorageUsage> usagesOn(UserStorageUsagePage page) {
    List<StorageUsage> usages = new ArrayList<>();

    for (UserStorageUsage listed : page.getItems()) {
      usages.add(listed.getUsage());
    }

    return usages;
  }
}

package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A page of the store's listing, sorted for the sweep")
class SweptPageTest {

  private static final Instant GRACE_ENDS_AT = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant OLD = GRACE_ENDS_AT.minusSeconds(1);
  private static final String OWN_KEY = "7/0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f";
  private static final String OTHER_OWN_KEY = "7/11111111-2222-3333-4444-555555555555";

  @Test
  @DisplayName("an own object is old only before the grace period's end, not at it")
  void anOwnObjectIsOldOnlyBeforeTheGracePeriodsEnd() {
    SweptPage page = SweptPage.of(
        List.of(new StoredObject(OWN_KEY, OLD), new StoredObject(OTHER_OWN_KEY, GRACE_ENDS_AT)), GRACE_ENDS_AT);

    assertThat(page.oldOwnKeys()).containsExactly(OWN_KEY);
    assertThat(page.foreignKeys()).isEmpty();
  }

  @Test
  @DisplayName("a key the application would not have made is foreign however old it is")
  void aKeyTheApplicationWouldNotHaveMadeIsForeign() {
    SweptPage page = SweptPage.of(
        List.of(new StoredObject("exports/report.csv", OLD), new StoredObject(OWN_KEY, OLD)), GRACE_ENDS_AT);

    assertThat(page.foreignKeys()).containsExactly("exports/report.csv");
    assertThat(page.oldOwnKeys()).containsExactly(OWN_KEY);
  }

  @Test
  void twoReportsAddUpCountByCount() {
    SweepReport both = new SweepReport(1, 2, 3, 4).plus(new SweepReport(10, 20, 30, 40));

    assertThat(both).isEqualTo(new SweepReport(11, 22, 33, 44));
  }

  @Test
  void theOrphansAreTheOldOwnKeysNoRowNames() {
    SweptPage page = SweptPage.of(
        List.of(new StoredObject(OWN_KEY, OLD), new StoredObject(OTHER_OWN_KEY, OLD)), GRACE_ENDS_AT);

    assertThat(page.keysNotAmong(List.of(OTHER_OWN_KEY))).containsExactly(OWN_KEY);
    assertThat(page.keysNotAmong(List.of(OWN_KEY, OTHER_OWN_KEY))).isEmpty();
  }
}

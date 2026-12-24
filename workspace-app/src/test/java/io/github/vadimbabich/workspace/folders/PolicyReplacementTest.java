package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.folders.PolicyReplacement.LevelChange;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("What turns an item's policies into the requested ones")
class PolicyReplacementTest {

  private static final short LIST = 1;
  private static final short READ = 2;
  private static final short WRITE = 3;
  private static final RequiredAttributes EVERYONE = RequiredAttributes.ofEveryone();
  private static final RequiredAttributes HEIDI = RequiredAttributes.ofUser("sub-heidi");
  private static final RequiredAttributes IVAN = RequiredAttributes.ofUser("sub-ivan");

  @Test
  void anItemWithoutPoliciesGetsEveryRequestedOne() {
    RequestedPolicy forEveryone = new RequestedPolicy(EVERYONE, READ);
    RequestedPolicy forHeidi = new RequestedPolicy(HEIDI, WRITE);

    PolicyReplacement replacement = PolicyReplacement.of(List.of(), requested(forEveryone, forHeidi));

    assertThat(replacement.added()).containsExactly(forEveryone, forHeidi);
    assertThat(replacement.changed()).isEmpty();
    assertThat(replacement.removed()).isEmpty();
  }

  @Test
  @DisplayName("a policy requested as it is stays untouched, so it keeps who set it and when")
  void aPolicyRequestedAsItIsStaysUntouched() {
    AccessPolicy forEveryone = stored(1, EVERYONE, READ);

    PolicyReplacement replacement = PolicyReplacement.of(
        List.of(forEveryone), requested(new RequestedPolicy(EVERYONE, READ)));

    assertThat(replacement.added()).isEmpty();
    assertThat(replacement.changed()).isEmpty();
    assertThat(replacement.removed()).isEmpty();
  }

  @Test
  void aPolicyRequestedAtAnotherLevelChangesItsLevel() {
    AccessPolicy forEveryone = stored(1, EVERYONE, READ);

    PolicyReplacement replacement = PolicyReplacement.of(
        List.of(forEveryone), requested(new RequestedPolicy(EVERYONE, LIST)));

    assertThat(replacement.changed()).containsExactly(new LevelChange(forEveryone, LIST));
    assertThat(replacement.added()).isEmpty();
    assertThat(replacement.removed()).isEmpty();
  }

  @Test
  void aPolicyTheRequestLeavesOutIsRemoved() {
    AccessPolicy forEveryone = stored(1, EVERYONE, READ);
    AccessPolicy forHeidi = stored(2, HEIDI, WRITE);

    PolicyReplacement replacement = PolicyReplacement.of(
        List.of(forEveryone, forHeidi), requested(new RequestedPolicy(HEIDI, WRITE)));

    assertThat(replacement.removed()).containsExactly(forEveryone);
    assertThat(replacement.added()).isEmpty();
    assertThat(replacement.changed()).isEmpty();
  }

  @Test
  void anEmptyRequestRemovesEveryPolicy() {
    AccessPolicy forEveryone = stored(1, EVERYONE, READ);
    AccessPolicy forHeidi = stored(2, HEIDI, WRITE);

    PolicyReplacement replacement = PolicyReplacement.of(List.of(forEveryone, forHeidi), requested());

    assertThat(replacement.removed()).containsExactly(forEveryone, forHeidi);
  }

  @Test
  @DisplayName("one request removes, changes and adds: policies are told apart by their attributes alone")
  void oneRequestRemovesChangesAndAdds() {
    AccessPolicy forEveryone = stored(1, EVERYONE, READ);
    AccessPolicy forHeidi = stored(2, HEIDI, WRITE);
    RequestedPolicy forIvan = new RequestedPolicy(IVAN, WRITE);

    PolicyReplacement replacement = PolicyReplacement.of(
        List.of(forEveryone, forHeidi), requested(forIvan, new RequestedPolicy(HEIDI, READ)));

    assertThat(replacement.removed()).containsExactly(forEveryone);
    assertThat(replacement.changed()).containsExactly(new LevelChange(forHeidi, READ));
    assertThat(replacement.added()).containsExactly(forIvan);
  }

  private static RequestedPolicies requested(RequestedPolicy... policies) {
    return new RequestedPolicies(List.of(policies));
  }

  private static AccessPolicy stored(long id, RequiredAttributes attributes, short level) {
    return new AccessPolicy(id, 1L, 10L, attributes, level, "sub-alice", Instant.parse("2026-01-01T00:00:00Z"));
  }
}

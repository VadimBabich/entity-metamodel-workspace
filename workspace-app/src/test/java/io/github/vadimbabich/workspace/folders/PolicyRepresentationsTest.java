package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.contract.model.ItemPolicies;
import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("An item's policies as the API shows them")
class PolicyRepresentationsTest {

  private static final short READ = 2;

  @Test
  @DisplayName("a stored policy naming an attribute the API cannot show fails the read: empty attributes mean everyone")
  void aStoredPolicyNamingAnAttributeTheApiCannotShowFailsTheRead() {
    RequiredAttributes forADepartment = new RequiredAttributes(Map.of("department", "finance"));
    RequiredAttributes forAUserOfADepartment = new RequiredAttributes(Map.of("sub", "sub-heidi", "team", "north"));

    for (RequiredAttributes notShowable : List.of(forADepartment, forAUserOfADepartment)) {
      List<SetPolicy> setPolicies = List.of(stored(notShowable));

      assertThatThrownBy(() -> PolicyRepresentations.policiesOf(setPolicies))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("7");
    }
  }

  @Test
  void aStoredPolicyForEveryoneOrForOneUserIsShown() {
    ItemPolicies shown = PolicyRepresentations.policiesOf(List.of(
        stored(RequiredAttributes.ofEveryone()), stored(RequiredAttributes.ofUser("sub-heidi"))));

    assertThat(shown.getPolicies()).extracting(policy -> policy.getAttributes().getSubject())
        .containsExactly(null, "sub-heidi");
  }

  private static SetPolicy stored(RequiredAttributes attributes) {
    AccessPolicy policy = new AccessPolicy(
        7L, 1L, 10L, attributes, READ, null, Instant.parse("2026-01-01T00:00:00Z"));

    return new SetPolicy(policy, Optional.empty());
  }
}

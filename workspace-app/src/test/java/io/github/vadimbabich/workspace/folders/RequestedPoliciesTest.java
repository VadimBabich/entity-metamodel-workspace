package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.contract.model.AccessLevel;
import io.github.vadimbabich.workspace.contract.model.NewItemPolicies;
import io.github.vadimbabich.workspace.contract.model.NewItemPolicy;
import io.github.vadimbabich.workspace.contract.model.PolicyAttributes;
import io.github.vadimbabich.workspace.domain.RequiredAttributes;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.error.InvalidInput;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.net.URI;
import java.util.List;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The policies a request asks an item to have")
class RequestedPoliciesTest {

  private static final short READ = 2;
  private static final short ASSIGN = 5;

  @Test
  @DisplayName("a policy without a subject is for everyone, one with a subject for that user, in the order sent")
  void aPolicyIsForEveryoneOrForTheUserItNames() {
    NewItemPolicies body = new NewItemPolicies(List.of(
        new NewItemPolicy(forEveryone(), AccessLevel.READ),
        new NewItemPolicy(forUser("sub-heidi"), AccessLevel.ASSIGN)));

    RequestedPolicies requested = RequestedPolicies.of(body);

    assertThat(requested.policies()).containsExactly(
        new RequestedPolicy(RequiredAttributes.ofEveryone(), READ),
        new RequestedPolicy(RequiredAttributes.ofUser("sub-heidi"), ASSIGN));
  }

  @Test
  void anEmptyListAsksForNoPolicy() {
    RequestedPolicies requested = RequestedPolicies.of(new NewItemPolicies(List.of()));

    assertThat(requested.policies()).isEmpty();
  }

  @Test
  @DisplayName("a second policy for the same attributes is refused as an invalid request that points at it")
  void aSecondPolicyForTheSameAttributesIsRefused() {
    NewItemPolicies body = new NewItemPolicies(List.of(
        new NewItemPolicy(forUser("sub-heidi"), AccessLevel.READ),
        new NewItemPolicy(forEveryone(), AccessLevel.READ),
        new NewItemPolicy(forUser("sub-heidi"), AccessLevel.ASSIGN)));

    assertThatThrownBy(() -> RequestedPolicies.of(body))
        .asInstanceOf(InstanceOfAssertFactories.type(ProblemConditionException.class))
        .satisfies(refusal -> {
          assertThat(refusal.getBody().getType()).isEqualTo(URI.create(ProblemTypes.INVALID_REQUEST));
          assertThat(refusal.getBody().getProperties()).extractingByKey("errors")
              .asInstanceOf(InstanceOfAssertFactories.list(InvalidInput.class))
              .extracting(InvalidInput::pointer)
              .containsExactly("/policies/2");
        });
  }

  private static PolicyAttributes forEveryone() {
    return new PolicyAttributes();
  }

  private static PolicyAttributes forUser(String subject) {
    return new PolicyAttributes().subject(subject);
  }
}

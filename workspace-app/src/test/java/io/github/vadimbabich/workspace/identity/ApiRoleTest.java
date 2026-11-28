package io.github.vadimbabich.workspace.identity;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.TestCallers;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class ApiRoleTest {

  @Test
  void eachApiRoleHasTheLevelOfItsPlaceInTheLadder() {
    assertThat(ApiRole.values()).hasSameSizeAs(TestCallers.API_ROLES);

    for (int position = 0; position < TestCallers.API_ROLES.size(); position++) {
      String roleName = TestCallers.API_ROLES.get(position);

      assertThat(ApiRole.highestLevelAmong(List.of(authorityOf(roleName))))
          .as("the level of %s", roleName)
          .isEqualTo(position + 1);
    }
  }

  @Test
  void theLevelIsTheHighestRoleHeld() {
    List<GrantedAuthority> listAndWrite = List.of(authorityOf("list"), authorityOf("write"));

    assertThat(ApiRole.highestLevelAmong(listAndWrite)).isEqualTo(3);
  }

  @Test
  void aRoleTheApiDoesNotDefineGivesNoLevel() {
    assertThat(ApiRole.highestLevelAmong(List.of(authorityOf("uma_protection")))).isZero();
  }

  private static GrantedAuthority authorityOf(String roleName) {
    return new SimpleGrantedAuthority(roleName);
  }
}

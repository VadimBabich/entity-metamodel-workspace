package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.config.RoleNames;
import java.util.Collection;
import org.springframework.security.core.GrantedAuthority;

// Each role includes the ones before it. A caller's level is the highest role held, 0 for none.
enum ApiRole {

  LIST(RoleNames.LIST, 1),
  READ(RoleNames.READ, 2),
  WRITE(RoleNames.WRITE, 3),
  DELETE(RoleNames.DELETE, 4),
  ASSIGN(RoleNames.ASSIGN, 5);

  static final int NO_ROLE = 0;

  private final String roleName;
  private final int level;

  ApiRole(String roleName, int level) {
    this.roleName = roleName;
    this.level = level;
  }

  static int highestLevelAmong(Collection<? extends GrantedAuthority> authorities) {
    int highestLevel = NO_ROLE;

    for (GrantedAuthority authority : authorities) {
      int grantedLevel = levelOf(authority);

      highestLevel = Math.max(highestLevel, grantedLevel);
    }

    return highestLevel;
  }

  private static int levelOf(GrantedAuthority authority) {
    for (ApiRole role : values()) {
      if (role.roleName.equals(authority.getAuthority())) {
        return role.level;
      }
    }

    return NO_ROLE;
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.AccessLevel;
import java.util.List;

// A level is stored as its rank, which the access views compare.
final class PolicyLevels {

  private static final List<AccessLevel> BY_RANK = List.of(
      AccessLevel.NONE, AccessLevel.LIST, AccessLevel.READ, AccessLevel.WRITE, AccessLevel.DELETE, AccessLevel.ASSIGN);

  private PolicyLevels() {
  }

  static short storedLevelOf(AccessLevel level) {
    return (short) BY_RANK.indexOf(level);
  }

  static AccessLevel levelOf(short storedLevel) {
    return BY_RANK.get(storedLevel);
  }
}

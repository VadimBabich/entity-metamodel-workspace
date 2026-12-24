package io.github.vadimbabich.workspace.access;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

// The access rules item by item, folded from the top down: a policy never lowers the owner of its scope or of a
// folder above it, and raises them only if it matches them; then the owner's floor and the role's ceiling. An item
// under a trashed folder gets nothing; its own trash mark is the query's filter, not an access rule. A caller who
// stands in has the place of every inactive owner, and matches policies as themselves.
final class ReferenceAccess {

  private static final int NONE = 0;
  private static final int LIST = 1;
  private static final int DELETE = 4;
  private static final int ASSIGN = 5;

  private final AccessTree tree;

  ReferenceAccess(AccessTree tree) {
    this.tree = tree;
  }

  Permission of(Caller caller, AccessTree.Item item) {
    List<AccessTree.Item> path = pathFrom(item);

    if (liesUnderATrashedFolder(path)) {
      return Permission.of(NONE, item.folder(), false);
    }

    int foldedLevel = foldedFromTheTopScopeDown(path, caller);
    boolean ownsOnPath = ownsAtOrAbove(path, 0, caller);

    int dataLevel = Math.min(foldedLevel, DELETE);
    if (hasThePlaceOf(item.owner(), caller)) {
      dataLevel = Math.max(dataLevel, LIST);
    }
    dataLevel = Math.min(dataLevel, Math.min(caller.roleLevel(), DELETE));

    boolean setsPolicies = ownsOnPath || foldedLevel == ASSIGN;
    boolean canAssign = caller.roleLevel() == ASSIGN && setsPolicies;

    return Permission.of(dataLevel, item.folder(), canAssign);
  }

  private int foldedFromTheTopScopeDown(List<AccessTree.Item> path, Caller caller) {
    int level = NONE;

    for (int depth = path.size() - 1; depth >= 0; depth--) {
      List<AccessTree.Policy> scope = tree.policiesOn(path.get(depth));
      if (scope.isEmpty()) {
        continue;
      }

      int matchedHere = highestMatched(scope, caller);
      if (ownsAtOrAbove(path, depth, caller)) {
        level = Math.max(matchedHere, level);
      } else {
        level = matchedHere;
      }
    }
    return level;
  }

  private static int highestMatched(List<AccessTree.Policy> scope, Caller caller) {
    int highestMatched = NONE;

    for (AccessTree.Policy policy : scope) {
      if (caller.holdsEvery(policy.attributes())) {
        highestMatched = Math.max(highestMatched, policy.level());
      }
    }
    return highestMatched;
  }

  private List<AccessTree.Item> pathFrom(AccessTree.Item item) {
    List<AccessTree.Item> path = new ArrayList<>();
    AccessTree.@Nullable Item current = item;

    while (current != null) {
      path.add(current);
      current = tree.parentOf(current);
    }
    return List.copyOf(path);
  }

  private boolean liesUnderATrashedFolder(List<AccessTree.Item> path) {
    for (int depth = 1; depth < path.size(); depth++) {
      if (tree.isTrashed(path.get(depth))) {
        return true;
      }
    }
    return false;
  }

  private boolean ownsAtOrAbove(List<AccessTree.Item> path, int fromDepth, Caller caller) {
    for (int depth = fromDepth; depth < path.size(); depth++) {
      if (hasThePlaceOf(path.get(depth).owner(), caller)) {
        return true;
      }
    }
    return false;
  }

  private boolean hasThePlaceOf(@Nullable String owner, Caller caller) {
    if (caller.sub().equals(owner)) {
      return true;
    }

    return caller.standsIn() && tree.isInactive(owner);
  }

  record Caller(String sub, Map<String, String> attributes, int roleLevel, boolean standsIn) {

    Caller(String sub, Map<String, String> attributes, int roleLevel) {
      this(sub, attributes, roleLevel, false);
    }

    boolean holdsEvery(Map<String, String> required) {
      for (Map.Entry<String, String> requirement : required.entrySet()) {
        if (!Objects.equals(attributes.get(requirement.getKey()), requirement.getValue())) {
          return false;
        }
      }
      return true;
    }
  }

  record Permission(boolean visible, boolean canList, boolean canRead, boolean canWrite, boolean canDelete,
                    boolean canAssign) {

    static Permission of(int dataLevel, boolean folder, boolean canAssign) {
      boolean visible = dataLevel >= LIST;

      return new Permission(visible, folder && visible, dataLevel >= 2, dataLevel >= 3, dataLevel >= DELETE, canAssign);
    }

    static Permission fromRow(@Nullable Boolean visible, @Nullable Boolean canList, @Nullable Boolean canRead,
                              @Nullable Boolean canWrite, @Nullable Boolean canDelete, @Nullable Boolean canAssign) {
      return new Permission(Objects.requireNonNull(visible, "visible is null"),
          Objects.requireNonNull(canList, "can_list is null"),
          Objects.requireNonNull(canRead, "can_read is null"),
          Objects.requireNonNull(canWrite, "can_write is null"),
          Objects.requireNonNull(canDelete, "can_delete is null"),
          Objects.requireNonNull(canAssign, "can_assign is null"));
    }
  }
}

package io.github.vadimbabich.workspace.access;

import io.github.vadimbabich.workspace.access.ReferenceAccess.Caller;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

// Drawn so that every rule meets every other: owners at several depths, active, inactive or unknown; policies that
// match, miss or name one user; and callers of every role that matters, with and without the stand-in's.
final class RandomPolicies {

  private static final List<String> OWNERS = List.of("ann", "ben", "cid", "dee");
  private static final List<Map<String, String>> POLICY_SUBJECTS = List.of(
      Map.of(),
      Map.of("department", "sales"),
      Map.of("department", "legal"),
      Map.of("sub", "ben"),
      Map.of("department", "sales", "team", "north"));
  private static final List<Integer> ROLE_LEVELS = List.of(0, 1, 3, 5);

  private RandomPolicies() {
  }

  static String ownerFor(Random random) {
    return OWNERS.get(random.nextInt(OWNERS.size()));
  }

  static void placeOn(AccessTree company, Random random) {
    if (random.nextInt(4) > 0) {
      company.addPolicy(company.root(), Map.of(), 4);
    }

    for (AccessTree.Item item : company.itemsBelowRoot()) {
      if (random.nextInt(4) == 0) {
        placeOneOrTwo(company, item, random);
      }
    }
  }

  static void recordOwners(AccessTree company, Random random) {
    AccessTree.UserRow[] userRows = AccessTree.UserRow.values();

    for (String owner : OWNERS) {
      company.recordUser(owner, userRows[random.nextInt(userRows.length)]);
    }
  }

  static List<Caller> callers() {
    List<Caller> callers = new ArrayList<>();
    List<String> subs = new ArrayList<>(OWNERS);
    subs.add("eve");

    for (String sub : subs) {
      for (int roleLevel : ROLE_LEVELS) {
        callers.add(new Caller(sub, Map.of("sub", sub), roleLevel));
        callers.add(new Caller(sub, Map.of("sub", sub, "department", "sales", "team", "north"), roleLevel));
        callers.add(new Caller(sub, Map.of("sub", sub, "department", "legal"), roleLevel));
      }
    }

    for (String standIn : List.of("ben", "eve")) {
      for (int roleLevel : ROLE_LEVELS) {
        callers.add(new Caller(standIn, Map.of("sub", standIn), roleLevel, true));
      }
    }
    return List.copyOf(callers);
  }

  private static void placeOneOrTwo(AccessTree company, AccessTree.Item item, Random random) {
    int first = random.nextInt(POLICY_SUBJECTS.size());
    company.addPolicy(item, POLICY_SUBJECTS.get(first), random.nextInt(6));

    if (random.nextBoolean()) {
      int second = (first + 1 + random.nextInt(POLICY_SUBJECTS.size() - 1)) % POLICY_SUBJECTS.size();
      company.addPolicy(item, POLICY_SUBJECTS.get(second), random.nextInt(6));
    }
  }
}

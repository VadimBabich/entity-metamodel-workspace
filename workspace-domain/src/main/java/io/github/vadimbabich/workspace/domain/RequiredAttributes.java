package io.github.vadimbabich.workspace.domain;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What a caller must hold for a policy to match them, stored in the policy's row as one JSON object. A caller matches
 * when their own attributes contain every pair; no pair matches everyone in the company.
 */
public record RequiredAttributes(Map<String, String> pairs) {

  private static final String SUBJECT = "sub";
  private static final Set<String> SUBJECT_ALONE = Set.of(SUBJECT);

  public RequiredAttributes {
    pairs = Map.copyOf(pairs);
  }

  public static RequiredAttributes ofEveryone() {
    return new RequiredAttributes(Map.of());
  }

  public static RequiredAttributes ofUser(String subject) {
    return new RequiredAttributes(Map.of(SUBJECT, subject));
  }

  /** False when a pair names anything but one user: such attributes were not set through the API. */
  public boolean nameAtMostOneUser() {
    return SUBJECT_ALONE.containsAll(pairs.keySet());
  }

  public Optional<String> subject() {
    return Optional.ofNullable(pairs.get(SUBJECT));
  }
}

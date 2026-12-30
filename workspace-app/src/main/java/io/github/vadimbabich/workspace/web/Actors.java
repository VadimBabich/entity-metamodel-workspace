package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Names a user the same way in every operation. */
public final class Actors {

  private Actors() {
  }

  public static Actor actorOf(@Nullable String subject, @Nullable ActorName knownUser) {
    Actor actor = new Actor(Objects.requireNonNull(subject));

    if (knownUser != null) {
      actor.displayName(knownUser.getDisplayName());
    }

    return actor;
  }
}

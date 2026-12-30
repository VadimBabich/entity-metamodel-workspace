package io.github.vadimbabich.workspace.query;

import org.jspecify.annotations.Nullable;

/** The name of a user a row stores by subject, read from the user joined with {@link ActorConditions}. */
public interface ActorName {

  @Nullable String getDisplayName();
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Tag;
import java.util.List;

@FunctionalInterface
interface TagPrecondition {

  boolean holdsFor(List<Tag> currentTags);
}

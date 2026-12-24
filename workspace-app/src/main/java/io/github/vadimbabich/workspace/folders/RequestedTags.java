package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.NewItemTags;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

// Two spellings of one tag stay two names here: only the database folds a name.
record RequestedTags(List<TagName> names) {

  static RequestedTags of(NewItemTags sentTags, int longestName) {
    Set<TagName> distinctNames = new LinkedHashSet<>();

    for (String sentName : sentTags.getTags()) {
      distinctNames.add(TagName.typed(sentName, longestName));
    }

    return new RequestedTags(List.copyOf(distinctNames));
  }
}

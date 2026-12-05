package io.github.vadimbabich.workspace.folders;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The folders below a root as whole levels. A search that found more folders than the limit was cut inside its
 * deepest level, so that level is left out and the tree says it was truncated.
 */
record BoundedTree(List<Entry> entries, boolean truncated) {

  record Entry(BranchFolder folder, int depth) {
  }

  static BoundedTree ofWholeLevels(long rootId, List<BranchFolder> foldersFound, int folderLimit) {
    Map<Long, Integer> depthByFolderId = depthsBelow(rootId, foldersFound);
    int deepestLevelFound = deepestOf(depthByFolderId);
    boolean truncated = foldersFound.size() > folderLimit;

    int deepestLevelKept = deepestLevelFound;
    if (truncated) {
      deepestLevelKept = deepestLevelFound - 1;
    }

    List<Entry> entries = new ArrayList<>();

    for (int depth = 1; depth <= deepestLevelKept; depth++) {
      entries.addAll(entriesAt(depth, foldersFound, depthByFolderId));
    }

    return new BoundedTree(List.copyOf(entries), truncated);
  }

  private static Map<Long, Integer> depthsBelow(long rootId, List<BranchFolder> foldersFound) {
    Map<Long, List<BranchFolder>> subfoldersByParentId = subfoldersByParentId(foldersFound);
    Map<Long, Integer> depthByFolderId = new HashMap<>();

    List<BranchFolder> currentLevel = subfoldersByParentId.getOrDefault(rootId, List.of());
    int currentDepth = 1;

    while (!currentLevel.isEmpty()) {
      List<BranchFolder> nextLevel = new ArrayList<>();

      for (BranchFolder folder : currentLevel) {
        depthByFolderId.put(folder.id(), currentDepth);
        nextLevel.addAll(subfoldersByParentId.getOrDefault(folder.id(), List.of()));
      }

      currentLevel = nextLevel;
      currentDepth++;
    }

    return depthByFolderId;
  }

  private static Map<Long, List<BranchFolder>> subfoldersByParentId(List<BranchFolder> foldersFound) {
    Map<Long, List<BranchFolder>> subfoldersByParentId = new HashMap<>();

    for (BranchFolder folder : foldersFound) {
      subfoldersByParentId.computeIfAbsent(folder.parentId(), _ -> new ArrayList<>()).add(folder);
    }

    return subfoldersByParentId;
  }

  private static int deepestOf(Map<Long, Integer> depthByFolderId) {
    int deepest = 0;

    for (int depth : depthByFolderId.values()) {
      deepest = Math.max(deepest, depth);
    }

    return deepest;
  }

  private static List<Entry> entriesAt(int depth, List<BranchFolder> foldersFound, Map<Long, Integer> depthByFolderId) {
    List<Entry> levelEntries = new ArrayList<>();

    for (BranchFolder folder : foldersFound) {
      Integer folderDepth = depthByFolderId.get(folder.id());

      if (folderDepth != null && folderDepth == depth) {
        levelEntries.add(new Entry(folder, depth));
      }
    }

    return levelEntries;
  }
}

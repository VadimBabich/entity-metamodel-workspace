package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A bounded tree holds whole levels within its folder limit")
class BoundedTreeTest {

  private static final long ROOT = 1;
  private static final BranchFolder BETA = new BranchFolder(11, ROOT, "beta", false);
  private static final BranchFolder ALPHA = new BranchFolder(10, ROOT, "alpha", true);
  private static final BranchFolder ALPHA_ONE = new BranchFolder(20, 10, "alpha-one", true);
  private static final BranchFolder ALPHA_TWO = new BranchFolder(21, 10, "alpha-two", false);
  private static final BranchFolder DEEPEST = new BranchFolder(30, 20, "deepest", false);

  @Test
  @DisplayName("places each folder at its level, nearest level first, keeping the order found within a level")
  void placesEachFolderAtItsLevelNearestLevelFirst() {
    List<BranchFolder> foundByName = List.of(ALPHA, ALPHA_ONE, ALPHA_TWO, BETA, DEEPEST);

    BoundedTree tree = BoundedTree.ofWholeLevels(ROOT, foundByName, 10);

    assertThat(tree.entries()).extracting(entry -> entry.folder().name(), BoundedTree.Entry::depth).containsExactly(
        tuple("alpha", 1), tuple("beta", 1), tuple("alpha-one", 2), tuple("alpha-two", 2), tuple("deepest", 3));
    assertThat(tree.truncated()).isFalse();
  }

  @Test
  @DisplayName("a tree of exactly the limit is whole")
  void aTreeOfExactlyTheLimitIsWhole() {
    BoundedTree tree = BoundedTree.ofWholeLevels(ROOT, List.of(ALPHA, ALPHA_ONE, ALPHA_TWO, BETA), 4);

    assertThat(tree.entries()).hasSize(4);
    assertThat(tree.truncated()).isFalse();
  }

  @Test
  @DisplayName("one folder over the limit drops the deepest level found and says so")
  void oneFolderOverTheLimitDropsTheDeepestLevelFound() {
    BoundedTree tree = BoundedTree.ofWholeLevels(ROOT, List.of(ALPHA, ALPHA_ONE, BETA), 2);

    assertThat(tree.entries()).extracting(entry -> entry.folder().name()).containsExactly("alpha", "beta");
    assertThat(tree.truncated()).isTrue();
  }

  @Test
  @DisplayName("a first level over the limit leaves an empty, truncated tree")
  void aFirstLevelOverTheLimitLeavesAnEmptyTruncatedTree() {
    BoundedTree tree = BoundedTree.ofWholeLevels(ROOT, List.of(ALPHA, BETA), 1);

    assertThat(tree.entries()).isEmpty();
    assertThat(tree.truncated()).isTrue();
  }

  @Test
  @DisplayName("a folder without subfolders within reach is an empty, whole tree")
  void aFolderWithoutSubfoldersIsAnEmptyWholeTree() {
    BoundedTree tree = BoundedTree.ofWholeLevels(ROOT, List.of(), 10);

    assertThat(tree.entries()).isEmpty();
    assertThat(tree.truncated()).isFalse();
  }
}

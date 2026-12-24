package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

@DisplayName("The configured limits of the tree and of whole-list reads refuse values that would disable them")
class LimitPropertiesTest {

  private static final Duration RETRY_AFTER = Duration.ofSeconds(5);
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(70);
  private static final Duration HALF_A_SECOND = Duration.ofMillis(500);

  @Test
  @DisplayName("a tree holds at least one folder")
  void aTreeHoldsAtLeastOneFolder() {
    assertThat(new TreeProperties(1).folderLimit()).isEqualTo(1);
    assertThatThrownBy(() -> new TreeProperties(0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.tree.folder-limit");
  }

  @Test
  @DisplayName("folders nest at least one deep, and no deeper than a subtree read was measured to stay quick at")
  void foldersNestNoDeeperThanASubtreeReadStaysQuickAt() {
    FolderProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.folders", FolderProperties.class);

    assertThat(new FolderProperties(1).greatestDepth()).isEqualTo(1);
    assertThat(unconfigured.greatestDepth()).as("the default is the deepest the setting takes").isEqualTo(100);

    assertThatThrownBy(() -> new FolderProperties(0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.folders.greatest-depth");
    assertThatThrownBy(() -> new FolderProperties(101))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.folders.greatest-depth");
  }

  @Test
  @DisplayName("a tag's name, an item's tags and a company's tags each have a limit of at least one, within "
      + "what the contract takes")
  void theLimitsOfTagsAreAtLeastOneAndWithinTheContract() {
    TagProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.tags", TagProperties.class);

    assertThat(unconfigured).isEqualTo(new TagProperties(64, 20, 10_000));
    assertThat(new TagProperties(1, 1, 1)).isEqualTo(new TagProperties(1, 1, 1));
    assertThat(new TagProperties(255, 100, Integer.MAX_VALUE).perCompany()).isEqualTo(Integer.MAX_VALUE);

    assertThatThrownBy(() -> new TagProperties(0, 20, 10_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.tags.name-length");
    assertThatThrownBy(() -> new TagProperties(256, 20, 10_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.tags.name-length");
    assertThatThrownBy(() -> new TagProperties(64, 0, 10_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.tags.per-item");
    assertThatThrownBy(() -> new TagProperties(64, 101, 10_000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.tags.per-item");
    assertThatThrownBy(() -> new TagProperties(64, 20, 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.tags.per-company");
  }

  @Test
  @DisplayName("the trash keeps an item for some time, 30 days by default, and a purge job handles at least one")
  void theTrashKeepsAnItemForSomeTimeAndAJobHandlesAtLeastOne() {
    TrashProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.trash", TrashProperties.class);

    assertThat(unconfigured.retention()).hasDays(30);
    assertThat(unconfigured.purgesPerRun()).isEqualTo(100);
    assertThat(new TrashProperties(Duration.ofMillis(1), 1).purgesPerRun()).isEqualTo(1);

    assertThatThrownBy(() -> new TrashProperties(Duration.ZERO, 100))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.trash.retention");
    assertThatThrownBy(() -> new TrashProperties(Duration.ofDays(-1), 100))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.trash.retention");
    assertThatThrownBy(() -> new TrashProperties(Duration.ofDays(30), 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.trash.purges-per-run");
  }

  @Test
  @DisplayName("a caller runs at least one subtree read, and the instance at least as many as one caller")
  void aCallerRunsAtLeastOneSubtreeReadAndTheInstanceAtLeastAsMany() {
    assertThat(new SubtreeProperties(1, 1, RETRY_AFTER, READ_TIMEOUT).readsPerInstance()).isEqualTo(1);
    assertThatThrownBy(() -> new SubtreeProperties(0, 3, RETRY_AFTER, READ_TIMEOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.subtree.reads-per-caller");
    assertThatThrownBy(() -> new SubtreeProperties(2, 1, RETRY_AFTER, READ_TIMEOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("reads-per-instance");
  }

  @Test
  @DisplayName("a refused subtree read is told to wait at least a second, never Retry-After: 0")
  void aRefusedSubtreeReadIsToldToWaitAtLeastASecond() {
    assertThat(new SubtreeProperties(1, 3, Duration.ofSeconds(1), READ_TIMEOUT).retryAfter()).hasSeconds(1);
    assertThatThrownBy(() -> new SubtreeProperties(1, 3, HALF_A_SECOND, READ_TIMEOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.subtree.retry-after");
  }

  @Test
  @DisplayName("a subtree read's own timeout is longer than zero")
  void aSubtreeReadsOwnTimeoutIsLongerThanZero() {
    assertThatThrownBy(() -> new SubtreeProperties(1, 3, RETRY_AFTER, Duration.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.subtree.read-timeout");
  }

  @Test
  @DisplayName("the shared list's limits are checked as the subtree's, each refusal naming its own key")
  void theSharedListsLimitsAreCheckedAsTheSubtrees() {
    assertThat(new SharedItemsProperties(1, 1, RETRY_AFTER, READ_TIMEOUT).readsPerInstance()).isEqualTo(1);
    assertThatThrownBy(() -> new SharedItemsProperties(0, 3, RETRY_AFTER, READ_TIMEOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.shared-items.reads-per-caller");
    assertThatThrownBy(() -> new SharedItemsProperties(2, 1, RETRY_AFTER, READ_TIMEOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.shared-items.reads-per-instance");
    assertThatThrownBy(() -> new SharedItemsProperties(1, 3, HALF_A_SECOND, READ_TIMEOUT))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.shared-items.retry-after");
    assertThatThrownBy(() -> new SharedItemsProperties(1, 3, RETRY_AFTER, Duration.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.shared-items.read-timeout");
  }
}

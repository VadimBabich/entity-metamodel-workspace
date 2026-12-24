package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.workspace.domain.CallerCapabilities;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.net.URI;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("Item writes between two statements")
class ItemWriteServiceTest {

  private static final long COMPANY = 1;
  private static final long FOLDER = 7;
  private static final Caller ALICE = new Caller(COMPANY, 3, TestCallers.ALICE);

  private final NodeRepository nodes = mock(NodeRepository.class);
  private final ItemService items = mock(ItemService.class);
  private final ItemWriteService writes = new ItemWriteService(
      nodes, items, new WritableFolders(nodes), new FolderProperties(100));

  @Test
  @DisplayName("a folder gone after it was found writable is not found: the creation never completes empty")
  void aFolderGoneAfterItWasFoundWritableIsNotFound() {
    VisibleNode writableFolder = aWritableFolder();
    when(nodes.visibleItem(COMPANY, FOLDER)).thenReturn(Mono.just(writableFolder));
    when(nodes.holdTreeShapeOf(COMPANY)).thenReturn(Mono.empty());
    when(nodes.depthOf(COMPANY, FOLDER)).thenReturn(Mono.empty());

    Mono<ReadItem> creation = writes.createFolderIn(ALICE, FOLDER, new ItemName("Drafts"));

    StepVerifier.create(creation)
        .expectErrorSatisfies(ItemWriteServiceTest::saysItemNotFound)
        .verify();
  }

  private static void saysItemNotFound(Throwable refusal) {
    assertThat(refusal).isInstanceOf(ProblemConditionException.class);

    ProblemConditionException problem = (ProblemConditionException) refusal;
    URI problemType = problem.getBody().getType();
    assertThat(problemType).isEqualTo(URI.create(ProblemTypes.ITEM_NOT_FOUND));
  }

  private static VisibleNode aWritableFolder() {
    Node folder = Node.newFolder(COMPANY, 2, "Projects", "sub-seed");
    CallerCapabilities mayWrite = mock(CallerCapabilities.class);
    when(mayWrite.canWrite()).thenReturn(true);

    return new VisibleNode(folder, mayWrite, Optional.empty(), Optional.empty(), Optional.empty());
  }
}

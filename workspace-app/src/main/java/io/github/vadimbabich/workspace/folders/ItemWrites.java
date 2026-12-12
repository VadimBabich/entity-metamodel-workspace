package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.Optional;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// A name clash aborts the write's transaction, so the item holding the name is read in a second one, which a
// service method cannot do.
@Component
class ItemWrites {

  private static final String EXISTING_ITEM = "existingItemId";

  private final ItemWriteService writes;

  ItemWrites(ItemWriteService writes) {
    this.writes = writes;
  }

  Mono<ReadItem> createFolderIn(Caller caller, long folderId, ItemName name) {
    return namingTheHolderOnAClash(caller, writes.createFolderIn(caller, folderId, name));
  }

  Mono<ReadItem> createTopLevelFolder(Caller caller, ItemName name) {
    return namingTheHolderOnAClash(caller, writes.createTopLevelFolder(caller, name));
  }

  Mono<ReadItem> rename(Caller caller, long itemId, ItemName name) {
    return namingTheHolderOnAClash(caller, writes.rename(caller, itemId, name));
  }

  Mono<ReadItem> renameIfCurrent(Caller caller, long itemId, ItemName name, ItemPrecondition expectation) {
    return namingTheHolderOnAClash(caller, writes.renameIfCurrent(caller, itemId, name, expectation));
  }

  private Mono<ReadItem> namingTheHolderOnAClash(Caller caller, Mono<ReadItem> write) {
    return write.onErrorResume(NameTakenException.class, clash -> refusedNamingTheHolder(caller, clash));
  }

  private Mono<ReadItem> refusedNamingTheHolder(Caller caller, NameTakenException clash) {
    return writes.visibleItemHolding(caller, clash.folderId(), clash.name())
        .map(ItemWrites::nameTaken)
        .flatMap(Mono::error);
  }

  private static ProblemConditionException nameTaken(Optional<Long> visibleHolderId) {
    ProblemConditionException refusal = new ProblemConditionException(ProblemCondition.NAME_TAKEN);

    visibleHolderId
        .map(WireIdentifiers::wireFormOf)
        .ifPresent(holderId -> refusal.getBody().setProperty(EXISTING_ITEM, holderId));

    return refusal;
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.TrashApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class TrashController implements TrashApi {

  private final FolderListingService listing;
  private final ItemWrites writes;
  private final ItemRepresentations representations;

  TrashController(FolderListingService listing, ItemWrites writes, ItemRepresentations representations) {
    this.listing = listing;
    this.writes = writes;
    this.representations = representations;
  }

  @Override
  public Mono<NodePage> listTrash(Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(caller -> listing.trash(caller, limit, cursor))
        .map(NodePages::pageOf);
  }

  @Override
  public Mono<Item> restoreItem(String itemId, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> writes.restore(caller, storedItemId))
        .map(restoredItem -> representations.withItsTag(restoredItem, exchange));
  }
}

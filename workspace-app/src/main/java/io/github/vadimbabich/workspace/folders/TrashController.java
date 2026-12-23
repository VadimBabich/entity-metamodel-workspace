package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.TrashApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.contract.model.Operation;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.operations.OperationRepresentations;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class TrashController implements TrashApi {

  private final FolderListingService listing;
  private final ItemWrites writes;
  private final PurgeService purges;
  private final ItemRepresentations representations;
  private final TrashProperties properties;

  TrashController(
      FolderListingService listing, ItemWrites writes, PurgeService purges, ItemRepresentations representations,
      TrashProperties properties) {
    this.listing = listing;
    this.writes = writes;
    this.purges = purges;
    this.representations = representations;
    this.properties = properties;
  }

  @Override
  public Mono<NodePage> listTrash(Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(caller -> listing.trash(caller, limit, cursor))
        .map(trashedItems -> NodePages.trashPageOf(trashedItems, properties.retention()));
  }

  @Override
  public Mono<Operation> purgeItem(String itemId, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> purges.purge(caller, storedItemId))
        .map(pendingPurge -> OperationRepresentations.accepted(pendingPurge, exchange))
        .switchIfEmpty(Mono.defer(() -> removedAtOnce(exchange)));
  }

  @Override
  public Mono<Item> restoreItem(String itemId, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> writes.restore(caller, storedItemId))
        .map(restoredItem -> representations.withItsTag(restoredItem, exchange));
  }

  // The generated interface answers 202, but an item removed at once has no operation.
  private static Mono<Operation> removedAtOnce(ServerWebExchange exchange) {
    exchange.getResponse().setStatusCode(HttpStatus.NO_CONTENT);

    return Mono.empty();
  }
}

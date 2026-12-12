package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ItemsApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemChanges;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class ItemsController implements ItemsApi {

  private final ItemService items;
  private final ItemWrites writes;
  private final ItemRepresentations representations;

  ItemsController(ItemService items, ItemWrites writes, ItemRepresentations representations) {
    this.items = items;
    this.writes = writes;
    this.representations = representations;
  }

  @Override
  public Mono<Item> getItem(String itemId, ItemView view, @Nullable String ifNoneMatch, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> items.itemById(caller, storedItemId))
        .map(readItem -> NodePages.itemOf(readItem, view))
        .flatMap(item -> representations.unlessNotModified(item, exchange));
  }

  @Override
  public Mono<Item> updateItem(
      String itemId, Mono<ItemChanges> itemChanges, @Nullable String ifMatch, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);
    Mono<ItemName> requestedName = itemChanges.map(changes -> new ItemName(changes.getName()));

    return Caller.current()
        .zipWith(requestedName, (caller, name) -> renamed(caller, storedItemId, name, exchange))
        .flatMap(rename -> rename)
        .map(renamedItem -> representations.withItsTag(renamedItem, exchange));
  }

  @Override
  public Mono<VersionPage> listFileVersions(String fileId, Integer page, Integer size, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);
    PageRequest pageRequest = PageRequest.of(page, size);

    return Caller.current()
        .flatMap(caller -> items.versionsOf(caller, storedFileId, pageRequest))
        .map(VersionPages::pageOf);
  }

  private Mono<ReadItem> renamed(Caller caller, long itemId, ItemName name, ServerWebExchange exchange) {
    HttpHeaders requestHeaders = exchange.getRequest().getHeaders();

    if (!representations.namesAnExpectedStateIn(requestHeaders)) {
      return writes.rename(caller, itemId, name);
    }

    ItemPrecondition expectation = representations.statedByIfMatchIn(requestHeaders);

    return writes.renameIfCurrent(caller, itemId, name, expectation);
  }
}

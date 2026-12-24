package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ItemsApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemChanges;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.contract.model.NewCopy;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.util.Optional;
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
  private final TrashService trash;
  private final ItemRepresentations representations;

  ItemsController(
      ItemService items, ItemWrites writes, TrashService trash, ItemRepresentations representations) {
    this.items = items;
    this.writes = writes;
    this.trash = trash;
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
    Mono<RequestedChanges> requestedChanges = itemChanges.map(RequestedChanges::of);

    return Caller.current()
        .zipWith(requestedChanges, (caller, changes) -> changed(caller, storedItemId, changes, exchange))
        .flatMap(change -> change)
        .map(changedItem -> representations.withItsTag(changedItem, exchange));
  }

  @Override
  public Mono<Item> copyItem(String itemId, Mono<NewCopy> newCopy, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(itemId);
    Mono<RequestedCopy> requestedCopy = newCopy.map(RequestedCopy::of);

    return Caller.current()
        .zipWith(requestedCopy, (caller, requested) -> writes.copy(caller, storedFileId, requested))
        .flatMap(copying -> copying)
        .map(copy -> representations.created(copy, exchange));
  }

  @Override
  public Mono<Void> trashItem(
      String itemId, Boolean force, @Nullable String ifMatch, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);
    FolderContent content = FolderContent.asForced(force);

    return Caller.current()
        .flatMap(caller -> trashed(caller, storedItemId, content, exchange));
  }

  @Override
  public Mono<VersionPage> listFileVersions(String fileId, Integer page, Integer size, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);
    PageRequest pageRequest = PageRequest.of(page, size);

    return Caller.current()
        .flatMap(caller -> items.versionsOf(caller, storedFileId, pageRequest))
        .map(VersionPages::pageOf);
  }

  private Mono<Void> trashed(Caller caller, long itemId, FolderContent content, ServerWebExchange exchange) {
    Optional<ItemPrecondition> expectation = expectationIn(exchange);

    if (expectation.isEmpty()) {
      return trash.trash(caller, itemId, content);
    }

    return trash.trashIfCurrent(caller, itemId, content, expectation.get());
  }

  private Mono<ReadItem> changed(Caller caller, long itemId, RequestedChanges changes, ServerWebExchange exchange) {
    if (changes.destination().isPresent()) {
      return moved(caller, itemId, changes.destination().get(), changes.newName(), exchange);
    }

    ItemName newName = changes.newName().orElseThrow();

    return renamed(caller, itemId, newName, exchange);
  }

  private Mono<ReadItem> moved(
      Caller caller, long itemId, Destination destination, Optional<ItemName> newName, ServerWebExchange exchange) {
    ItemPrecondition anyRevision = _ -> true;
    ItemPrecondition expectation = expectationIn(exchange).orElse(anyRevision);
    ItemMove move = new ItemMove(destination, newName, expectation);

    return writes.move(caller, itemId, move);
  }

  private Mono<ReadItem> renamed(Caller caller, long itemId, ItemName name, ServerWebExchange exchange) {
    Optional<ItemPrecondition> expectation = expectationIn(exchange);

    if (expectation.isEmpty()) {
      return writes.rename(caller, itemId, name);
    }

    return writes.renameIfCurrent(caller, itemId, name, expectation.get());
  }

  private Optional<ItemPrecondition> expectationIn(ServerWebExchange exchange) {
    HttpHeaders requestHeaders = exchange.getRequest().getHeaders();

    return representations.statedByIfMatchIn(requestHeaders);
  }
}

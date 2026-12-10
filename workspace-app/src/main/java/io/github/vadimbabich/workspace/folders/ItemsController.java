package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ItemsApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.contract.model.VersionPage;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.RepresentationTags;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class ItemsController implements ItemsApi {

  private final ItemService items;
  private final RepresentationTags tags;

  ItemsController(ItemService items, RepresentationTags tags) {
    this.items = items;
    this.tags = tags;
  }

  @Override
  public Mono<Item> getItem(String itemId, ItemView view, @Nullable String ifNoneMatch, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> items.itemById(caller, storedItemId))
        .map(readItem -> NodePages.itemOf(readItem, view))
        .flatMap(item -> taggedUnlessNotModified(item, exchange));
  }

  @Override
  public Mono<VersionPage> listFileVersions(String fileId, Integer page, Integer size, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);
    PageRequest pageRequest = PageRequest.of(page, size);

    return Caller.current()
        .flatMap(caller -> items.versionsOf(caller, storedFileId, pageRequest))
        .map(VersionPages::pageOf);
  }

  private Mono<Item> taggedUnlessNotModified(Item item, ServerWebExchange exchange) {
    String currentTag = tags.strongTagOf(item);

    if (exchange.checkNotModified(currentTag)) {
      return Mono.empty();
    }

    return Mono.just(item);
  }
}

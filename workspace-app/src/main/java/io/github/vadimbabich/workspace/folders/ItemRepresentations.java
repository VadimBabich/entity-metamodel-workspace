package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ItemsApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.web.ExpectedTags;
import io.github.vadimbabich.workspace.web.RepresentationTags;
import java.net.URI;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

// A write answers with the representation and tag a read would give, so a client's next If-Match is what it read.
@Component
class ItemRepresentations {

  private final RepresentationTags tags;

  ItemRepresentations(RepresentationTags tags) {
    this.tags = tags;
  }

  Item created(ReadItem createdItem, ServerWebExchange exchange) {
    Item item = withItsTag(createdItem, exchange);
    URI location = UriComponentsBuilder.fromPath(ItemsApi.PATH_GET_ITEM).build(item.getId());

    exchange.getResponse().getHeaders().setLocation(location);

    return item;
  }

  Item withItsTag(ReadItem readItem, ServerWebExchange exchange) {
    Item item = NodePages.itemOf(readItem, ItemView.FULL);
    HttpHeaders responseHeaders = exchange.getResponse().getHeaders();

    responseHeaders.setETag(tags.strongTagOf(item));

    return item;
  }

  Mono<Item> unlessNotModified(Item item, ServerWebExchange exchange) {
    String currentTag = tags.strongTagOf(item);

    if (exchange.checkNotModified(currentTag)) {
      return Mono.empty();
    }

    return Mono.just(item);
  }

  // Either view's tag satisfies the precondition.
  Optional<ItemPrecondition> statedByIfMatchIn(HttpHeaders requestHeaders) {
    Optional<ExpectedTags> statedTags = ExpectedTags.statedByIfMatchIn(requestHeaders);

    if (statedTags.isEmpty()) {
      return Optional.empty();
    }

    ExpectedTags expectedTags = statedTags.get();

    return Optional.of(currentItem -> isNamedBy(expectedTags, currentItem));
  }

  private boolean isNamedBy(ExpectedTags expectedTags, ReadItem currentItem) {
    for (ItemView view : ItemView.values()) {
      String currentTag = tags.strongTagOf(NodePages.itemOf(currentItem, view));

      if (expectedTags.name(currentTag)) {
        return true;
      }

      if (expectedTags.name(tagBeforeTheThumbnailOf(currentItem, view))) {
        return true;
      }
    }

    return false;
  }

  private String tagBeforeTheThumbnailOf(ReadItem currentItem, ItemView view) {
    Item withoutItsThumbnail = NodePages.itemOf(currentItem, view);

    withoutItsThumbnail.setThumbnail(null);

    return tags.strongTagOf(withoutItsThumbnail);
  }
}

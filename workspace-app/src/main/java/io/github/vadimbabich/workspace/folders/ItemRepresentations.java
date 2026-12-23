package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ItemsApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.web.RepresentationTags;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

// A write answers with the representation and tag a read would give, so a client's next If-Match is what it read.
@Component
class ItemRepresentations {

  private static final String ANY_CURRENT_ITEM = "*";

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

  // Empty for an asterisk too: it asks only that the item exists, which every write checks anyway. Either view's tag
  // satisfies the precondition. The comparison is strong, so a weak tag matches nothing.
  Optional<ItemPrecondition> statedByIfMatchIn(HttpHeaders requestHeaders) {
    if (requestHeaders.getFirst(HttpHeaders.IF_MATCH) == null) {
      return Optional.empty();
    }

    List<String> expectedTags = tagsNamedByIfMatchIn(requestHeaders);

    if (expectedTags.contains(ANY_CURRENT_ITEM)) {
      return Optional.empty();
    }

    return Optional.of(currentItem -> isNamedBy(expectedTags, currentItem));
  }

  // Spring throws on a value that is no list of entity tags; such a value names no tag, so the precondition fails.
  private static List<String> tagsNamedByIfMatchIn(HttpHeaders requestHeaders) {
    try {
      return requestHeaders.getIfMatch();
    } catch (IllegalArgumentException _) {
      return List.of();
    }
  }

  private boolean isNamedBy(List<String> expectedTags, ReadItem currentItem) {
    for (ItemView view : ItemView.values()) {
      String currentTag = tags.strongTagOf(NodePages.itemOf(currentItem, view));

      if (expectedTags.contains(currentTag)) {
        return true;
      }
    }

    return false;
  }
}

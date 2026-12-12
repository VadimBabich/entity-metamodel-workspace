package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ItemsApi;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.contract.model.ItemView;
import io.github.vadimbabich.workspace.web.RepresentationTags;
import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;

// A write answers with the representation and tag a read would give.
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
}

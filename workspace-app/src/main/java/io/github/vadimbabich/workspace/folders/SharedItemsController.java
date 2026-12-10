package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.SharingApi;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.identity.Caller;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class SharedItemsController implements SharingApi {

  private final FolderListingService listing;
  private final SharedItemReadLimits sharedItemReads;

  SharedItemsController(FolderListingService listing, SharedItemReadLimits sharedItemReads) {
    this.listing = listing;
    this.sharedItemReads = sharedItemReads;
  }

  @Override
  public Mono<NodePage> listSharedItems(Integer limit, @Nullable String cursor, ServerWebExchange exchange) {
    return Caller.current()
        .flatMap(caller -> admittedSharedItems(caller, limit, cursor))
        .map(NodePages::pageOf);
  }

  private Mono<VisibleNodePage> admittedSharedItems(Caller caller, int limit, @Nullable String cursor) {
    Mono<VisibleNodePage> sharedItemsPage = listing.sharedItems(caller, limit, cursor);

    return sharedItemReads.admitted(caller.appUserId(), sharedItemsPage);
  }
}

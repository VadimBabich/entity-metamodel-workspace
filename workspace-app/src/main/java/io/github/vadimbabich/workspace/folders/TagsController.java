package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.TagsApi;
import io.github.vadimbabich.workspace.contract.model.ItemTags;
import io.github.vadimbabich.workspace.contract.model.NewItemTag;
import io.github.vadimbabich.workspace.contract.model.NewItemTags;
import io.github.vadimbabich.workspace.contract.model.TagPage;
import io.github.vadimbabich.workspace.domain.Tag;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class TagsController implements TagsApi {

  private final TagService tags;
  private final ItemTagRepresentations representations;
  private final TagProperties limits;

  TagsController(TagService tags, ItemTagRepresentations representations, TagProperties limits) {
    this.tags = tags;
    this.representations = representations;
    this.limits = limits;
  }

  @Override
  public Mono<ItemTags> getItemTags(String itemId, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);

    return Caller.current()
        .flatMap(caller -> tags.tagsOf(caller, storedItemId))
        .map(itemTags -> representations.withTheirETag(itemTags, exchange));
  }

  @Override
  public Mono<ItemTags> replaceItemTags(
      String itemId, Mono<NewItemTags> newItemTags, @Nullable String ifMatch, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);
    Mono<RequestedTags> requestedTags = newItemTags.map(sentTags -> RequestedTags.of(sentTags, limits.nameLength()));
    TagPrecondition expectation = expectationIn(exchange);

    return Caller.current()
        .zipWith(requestedTags, (caller, requested) -> tags.replace(caller, storedItemId, requested, expectation))
        .flatMap(replacedTags -> replacedTags)
        .map(itemTags -> representations.withTheirETag(itemTags, exchange));
  }

  @Override
  public Mono<ItemTags> setItemTag(String itemId, Mono<NewItemTag> newItemTag, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);
    Mono<TagName> typedName = newItemTag.map(sentTag -> TagName.typed(sentTag.getName(), limits.nameLength()));

    return Caller.current()
        .zipWith(typedName, (caller, name) -> tags.set(caller, storedItemId, name))
        .flatMap(taggedItem -> taggedItem)
        .map(itemTags -> representations.withTheirETag(itemTags, exchange));
  }

  @Override
  public Mono<Void> removeItemTag(String itemId, String tagId, ServerWebExchange exchange) {
    long storedItemId = WireIdentifiers.storedIdOf(itemId);
    long storedTagId = WireIdentifiers.storedIdOf(tagId);

    return Caller.current()
        .flatMap(caller -> tags.remove(caller, storedItemId, storedTagId));
  }

  @Override
  public Mono<TagPage> listTags(@Nullable String prefix, Integer page, Integer size, ServerWebExchange exchange) {
    PageRequest pageRequest = PageRequest.of(page, size);

    return Caller.current()
        .flatMap(caller -> listedTags(caller, prefix, pageRequest))
        .map(ItemTagRepresentations::pageOf);
  }

  private Mono<Slice<Tag>> listedTags(Caller caller, @Nullable String prefix, PageRequest pageRequest) {
    if (prefix == null) {
      return tags.tagsOfTheCompany(caller, pageRequest);
    }

    return tags.tagsBeginningWith(caller, prefix, pageRequest);
  }

  private TagPrecondition expectationIn(ServerWebExchange exchange) {
    HttpHeaders requestHeaders = exchange.getRequest().getHeaders();
    TagPrecondition anyTags = _ -> true;

    return representations.statedByIfMatchIn(requestHeaders).orElse(anyTags);
  }
}

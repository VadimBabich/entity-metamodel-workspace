package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.model.CompanyTag;
import io.github.vadimbabich.workspace.contract.model.ItemTags;
import io.github.vadimbabich.workspace.contract.model.TagPage;
import io.github.vadimbabich.workspace.domain.Tag;
import io.github.vadimbabich.workspace.web.ExpectedTags;
import io.github.vadimbabich.workspace.web.RepresentationTags;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.domain.Slice;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

// A change answers with the ETag a read would give, so a client can send it in its next If-Match.
@Component
class ItemTagRepresentations {

  private final RepresentationTags representationTags;

  ItemTagRepresentations(RepresentationTags representationTags) {
    this.representationTags = representationTags;
  }

  ItemTags withTheirETag(List<Tag> tags, ServerWebExchange exchange) {
    ItemTags itemTags = itemTagsOf(tags);
    HttpHeaders responseHeaders = exchange.getResponse().getHeaders();

    responseHeaders.setETag(representationTags.strongTagOf(itemTags));

    return itemTags;
  }

  Optional<TagPrecondition> statedByIfMatchIn(HttpHeaders requestHeaders) {
    Optional<ExpectedTags> statedETags = ExpectedTags.statedByIfMatchIn(requestHeaders);

    if (statedETags.isEmpty()) {
      return Optional.empty();
    }

    ExpectedTags expectedETags = statedETags.get();

    return Optional.of(currentTags -> areNamedBy(expectedETags, currentTags));
  }

  static TagPage pageOf(Slice<Tag> tags) {
    return new TagPage(companyTagsOf(tags.getContent()), tags.getNumber(), tags.getSize(), tags.hasNext());
  }

  private boolean areNamedBy(ExpectedTags expectedETags, List<Tag> currentTags) {
    String currentETag = representationTags.strongTagOf(itemTagsOf(currentTags));

    return expectedETags.name(currentETag);
  }

  private static ItemTags itemTagsOf(List<Tag> tags) {
    return new ItemTags(companyTagsOf(tags));
  }

  private static List<CompanyTag> companyTagsOf(List<Tag> tags) {
    List<CompanyTag> companyTags = new ArrayList<>();

    for (Tag tag : tags) {
      String tagId = WireIdentifiers.wireFormOf(Objects.requireNonNull(tag.id()));

      companyTags.add(new CompanyTag(tagId, tag.name()));
    }

    return companyTags;
  }
}

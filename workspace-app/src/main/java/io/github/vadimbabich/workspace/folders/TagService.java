package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.folders.Refusals.grantedOrRefused;
import static io.github.vadimbabich.workspace.folders.Refusals.refused;

import io.github.vadimbabich.workspace.domain.ItemTag;
import io.github.vadimbabich.workspace.domain.Tag;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

// Every change locks the item's row, then the company's tags. The row makes the item's count exact; the company's lock
// makes its count exact and keeps a tag that was found from vanishing with its last link before it is linked here.
@Service
class TagService {

  private static final String ASSIGNED_CHARACTERS_RULE = "tag_name_assigned_check";

  private final TagRepository tags;
  private final LiveItems liveItems;
  private final TagProperties limits;

  TagService(TagRepository tags, LiveItems liveItems, TagProperties limits) {
    this.tags = tags;
    this.liveItems = liveItems;
    this.limits = limits;
  }

  @Transactional(readOnly = true)
  Mono<List<Tag>> tagsOf(Caller caller, long itemId) {
    return readableItem(caller, itemId)
        .then(Mono.defer(() -> tags.tagsOf(caller.companyId(), itemId)));
  }

  @Transactional(readOnly = true)
  Mono<Slice<Tag>> tagsOfTheCompany(Caller caller, Pageable pageRequest) {
    return tags.inNameOrder(caller.companyId(), pageRequest);
  }

  @Transactional(readOnly = true)
  Mono<Slice<Tag>> tagsBeginningWith(Caller caller, String prefix, Pageable pageRequest) {
    return tags.beginningWith(caller.companyId(), prefix, pageRequest);
  }

  @Transactional
  Mono<List<Tag>> set(Caller caller, long itemId, TagName name) {
    return heldWritableItem(caller, itemId)
        .then(Mono.defer(() -> heldTagsOf(caller)))
        .then(Mono.defer(() -> given(caller, itemId, name)))
        .then(Mono.defer(() -> stillWritableItem(caller, itemId)))
        .then(Mono.defer(() -> tags.tagsOf(caller.companyId(), itemId)));
  }

  @Transactional
  Mono<Void> remove(Caller caller, long itemId, long tagId) {
    return heldWritableItem(caller, itemId)
        .then(Mono.defer(() -> detached(caller, itemId, tagId)))
        .then(Mono.defer(() -> stillWritableItem(caller, itemId)));
  }

  @Transactional
  Mono<List<Tag>> replace(Caller caller, long itemId, RequestedTags requested, TagPrecondition expectation) {
    return heldWritableItem(caller, itemId)
        .then(Mono.defer(() -> tags.tagsOf(caller.companyId(), itemId)))
        .filter(expectation::holdsFor)
        .switchIfEmpty(refused(ProblemCondition.PRECONDITION_FAILED))
        .flatMap(currentTags -> replaced(caller, itemId, requested, currentTags))
        .then(Mono.defer(() -> stillWritableItem(caller, itemId)))
        .then(Mono.defer(() -> tags.tagsOf(caller.companyId(), itemId)));
  }

  // A source without tags takes no lock: a tag set on it meanwhile comes after the copy.
  @Transactional
  Mono<Void> carryOver(Caller caller, long sourceId, long copyId) {
    return tags.tagsOf(caller.companyId(), sourceId)
        .filter(sourceTags -> !sourceTags.isEmpty())
        .flatMap(_ -> carriedOverUnderTheLock(caller, sourceId, copyId));
  }

  // Read again under the lock, so that each tag still exists when the copy is linked to it.
  private Mono<Void> carriedOverUnderTheLock(Caller caller, long sourceId, long copyId) {
    return heldTagsOf(caller)
        .then(Mono.defer(() -> tags.tagsOf(caller.companyId(), sourceId)))
        .flatMapMany(Flux::fromIterable)
        .concatMap(sourceTag -> attached(caller, copyId, sourceTag))
        .then();
  }

  private Mono<Void> readableItem(Caller caller, long itemId) {
    return liveItems.visibleItemOrNotFound(caller, itemId)
        .flatMap(visibleItem -> grantedOrRefused(visibleItem.capabilities().canRead(), visibleItem))
        .then();
  }

  private Mono<Void> writableItem(Caller caller, long itemId) {
    return liveItems.visibleItemOrNotFound(caller, itemId)
        .flatMap(visibleItem -> grantedOrRefused(visibleItem.capabilities().canWrite(), visibleItem))
        .then();
  }

  private Mono<Void> heldWritableItem(Caller caller, long itemId) {
    return writableItem(caller, itemId)
        .then(Mono.defer(() -> liveItems.heldLiveItem(caller, itemId)));
  }

  // Not redundant: the change may wait for another transaction, and only a later statement sees a policy lowered
  // meanwhile.
  private Mono<Void> stillWritableItem(Caller caller, long itemId) {
    return writableItem(caller, itemId);
  }

  // Removals go first: one may free a place in the company for a new name.
  private Mono<Void> replaced(Caller caller, long itemId, RequestedTags requested, List<Tag> currentTags) {
    Mono<List<Long>> requestedTagsTheCompanyHas = Flux.fromIterable(requested.names())
        .concatMap(name -> tags.tagNamed(caller.companyId(), name.text()))
        .map(TagService::idOf)
        .collectList();
    Mono<Void> eachRequestedGiven = Flux.fromIterable(requested.names())
        .concatMap(name -> given(caller, itemId, name))
        .then();

    return heldTagsOf(caller)
        .then(requestedTagsTheCompanyHas)
        .flatMap(keptTagIds -> withoutTheOthers(caller, itemId, currentTags, keptTagIds))
        .then(eachRequestedGiven);
  }

  private Mono<Void> withoutTheOthers(Caller caller, long itemId, List<Tag> currentTags, List<Long> keptTagIds) {
    List<Long> leavingTagIds = new ArrayList<>();

    for (Tag currentTag : currentTags) {
      if (!keptTagIds.contains(idOf(currentTag))) {
        leavingTagIds.add(idOf(currentTag));
      }
    }

    return Flux.fromIterable(leavingTagIds)
        .concatMap(leavingTagId -> detached(caller, itemId, leavingTagId))
        .then();
  }

  private Mono<Void> heldTagsOf(Caller caller) {
    return BusyTags.refusedWhileBusy(tags.holdTagsOf(caller.companyId()));
  }

  // Removing a tag's last link takes the lock as well.
  private Mono<Void> detached(Caller caller, long itemId, long tagId) {
    return BusyTags.refusedWhileBusy(tags.detach(caller.companyId(), itemId, tagId));
  }

  private Mono<Void> given(Caller caller, long itemId, TagName name) {
    return tags.tagsOf(caller.companyId(), itemId)
        .flatMap(currentTags -> givenBeside(caller, itemId, name, currentTags));
  }

  private Mono<Void> givenBeside(Caller caller, long itemId, TagName name, List<Tag> currentTags) {
    return tags.tagNamed(caller.companyId(), name.text())
        .map(Optional::of)
        .defaultIfEmpty(Optional.empty())
        .flatMap(knownTag -> givenKnownOrNew(caller, itemId, name, knownTag, currentTags));
  }

  private Mono<Void> givenKnownOrNew(
      Caller caller, long itemId, TagName name, Optional<Tag> knownTag, List<Tag> currentTags) {
    if (knownTag.isPresent() && isAmong(currentTags, knownTag.get())) {
      return Mono.empty();
    }

    if (currentTags.size() >= limits.perItem()) {
      return refused(ProblemCondition.TOO_MANY_TAGS_ON_ITEM);
    }

    if (knownTag.isPresent()) {
      return attached(caller, itemId, knownTag.get());
    }

    return created(caller, name)
        .flatMap(newTag -> attached(caller, itemId, newTag));
  }

  private Mono<Tag> created(Caller caller, TagName name) {
    Tag firstUsedTag = Tag.firstUsed(caller.companyId(), name.text(), caller.sub());

    return tags.tagsOfCompany(caller.companyId())
        .filter(tagsOfTheCompany -> tagsOfTheCompany < limits.perCompany())
        .switchIfEmpty(refused(ProblemCondition.TOO_MANY_TAGS_IN_COMPANY))
        .flatMap(_ -> tags.create(firstUsedTag))
        .onErrorMap(TagService::holdsAnUnassignedCharacter, TagService::invalidName);
  }

  private Mono<Void> attached(Caller caller, long itemId, Tag tag) {
    return tags.attach(ItemTag.newlyAttached(caller.companyId(), itemId, idOf(tag), caller.sub()));
  }

  private static boolean isAmong(List<Tag> currentTags, Tag tag) {
    for (Tag currentTag : currentTags) {
      if (idOf(currentTag) == idOf(tag)) {
        return true;
      }
    }

    return false;
  }

  // The database decides which characters are assigned: its Unicode tables fold the name.
  private static boolean holdsAnUnassignedCharacter(Throwable failure) {
    return failure instanceof DataIntegrityViolationException violation
        && ASSIGNED_CHARACTERS_RULE.equals(NameRefusals.constraintBrokenBy(violation));
  }

  private static ProblemConditionException invalidName(Throwable violation) {
    return new ProblemConditionException(ProblemCondition.INVALID_NAME);
  }

  private static long idOf(Tag storedTag) {
    return Objects.requireNonNull(storedTag.id());
  }
}

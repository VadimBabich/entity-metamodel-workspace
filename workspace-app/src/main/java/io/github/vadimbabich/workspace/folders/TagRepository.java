package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.config.CompanyLocks;
import io.github.vadimbabich.workspace.domain.ItemTag;
import io.github.vadimbabich.workspace.domain.ItemTag__;
import io.github.vadimbabich.workspace.domain.Tag;
import io.github.vadimbabich.workspace.domain.Tag__;
import io.github.vadimbabich.workspace.query.TagNames;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface TagRepository extends Repository<Tag, Long>, TagQueries, TagUpdates {
}

interface TagQueries {

  Mono<Tag> tagNamed(long companyId, String name);

  Mono<List<Tag>> tagsOf(long companyId, long nodeId);

  Mono<Long> tagsOfCompany(long companyId);

  Mono<Slice<Tag>> inNameOrder(long companyId, Pageable pageRequest);

  Mono<Slice<Tag>> beginningWith(long companyId, String prefix, Pageable pageRequest);
}

@Component
class TagQueriesImpl implements TagQueries {

  private static final Logger LOG = LoggerFactory.getLogger(TagQueriesImpl.class);
  private static final EntityRef<ItemTag> LINK = ItemTag__.ENTITY.as("link");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  TagQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<Tag> tagNamed(long companyId, String name) {
    FluentSelect<Tag> tagOfTheName = FluentSelect.from(Tag__.ENTITY)
        .where(Tag__.COMPANY_ID.is(companyId).and(TagNames.isNamed(name)));

    LOG.atDebug()
        .addKeyValue("queryName", "tagNamed")
        .addKeyValue("sqlPreview", () -> renderer.render(tagOfTheName).preview())
        .log("query");

    return executor.one(tagOfTheName);
  }

  // No limit: a change must see every tag of the item, and their number is bounded.
  @Override
  public Mono<List<Tag>> tagsOf(long companyId, long nodeId) {
    Condition onTheItem = ItemTag__.COMPANY_ID.of(LINK).is(companyId)
        .and(ItemTag__.NODE_ID.of(LINK).is(nodeId));
    FluentSelect<Tag> tagsInNameOrder = FluentSelect.from(Tag__.ENTITY)
        .join(LINK).on(linksTheTag())
        .where(onTheItem)
        .orderBy(Tag__.NAME_KEY.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "tagsOf")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(tagsInNameOrder).preview())
        .log("query");

    return executor.list(tagsInNameOrder);
  }

  @Override
  public Mono<Long> tagsOfCompany(long companyId) {
    FluentSelect<Tag> everyTag = FluentSelect.from(Tag__.ENTITY)
        .where(Tag__.COMPANY_ID.is(companyId));

    LOG.atDebug()
        .addKeyValue("queryName", "tagsOfCompany")
        .addKeyValue("sqlPreview", () -> renderer.render(everyTag).preview())
        .log("query");

    return executor.count(everyTag);
  }

  @Override
  public Mono<Slice<Tag>> inNameOrder(long companyId, Pageable pageRequest) {
    return sliceOf("inNameOrder", Tag__.COMPANY_ID.is(companyId), pageRequest);
  }

  @Override
  public Mono<Slice<Tag>> beginningWith(long companyId, String prefix, Pageable pageRequest) {
    Condition beginningWithThePrefix = Tag__.COMPANY_ID.is(companyId)
        .and(TagNames.beginsWith(prefix));

    return sliceOf("beginningWith", beginningWithThePrefix, pageRequest);
  }

  private Mono<Slice<Tag>> sliceOf(String queryName, Condition listedTags, Pageable pageRequest) {
    FluentSelect<Tag> tagsInNameOrder = FluentSelect.from(Tag__.ENTITY)
        .where(listedTags)
        .orderBy(Tag__.NAME_KEY.asc());

    LOG.atDebug()
        .addKeyValue("queryName", queryName)
        .addKeyValue("page", pageRequest.getPageNumber())
        .addKeyValue("size", pageRequest.getPageSize())
        .addKeyValue("sqlPreview", () -> renderer.render(tagsInNameOrder).preview())
        .log("query");

    return executor.slice(tagsInNameOrder, pageRequest);
  }

  private static Condition linksTheTag() {
    Condition sameTag = ItemTag__.TAG_ID.of(LINK).eq(Tag__.ID);
    Condition sameCompany = ItemTag__.COMPANY_ID.of(LINK).eq(Tag__.COMPANY_ID);

    return sameTag.and(sameCompany);
  }
}

interface TagUpdates {

  Mono<Void> holdTagsOf(long companyId);

  Mono<Tag> create(Tag firstUsedTag);

  Mono<Void> attach(ItemTag newLink);

  Mono<Void> detach(long companyId, long nodeId, long tagId);
}

@Component
class TagUpdatesImpl implements TagUpdates {

  private final R2dbcEntityTemplate entityTemplate;
  private final CompanyLocks companyLocks;

  TagUpdatesImpl(R2dbcEntityTemplate entityTemplate, CompanyLocks companyLocks) {
    this.entityTemplate = entityTemplate;
    this.companyLocks = companyLocks;
  }

  @Override
  public Mono<Void> holdTagsOf(long companyId) {
    return companyLocks.exclusiveOnTheTagsOf(companyId);
  }

  @Override
  public Mono<Tag> create(Tag firstUsedTag) {
    return entityTemplate.insert(firstUsedTag);
  }

  @Override
  public Mono<Void> attach(ItemTag newLink) {
    return entityTemplate.insert(newLink)
        .then();
  }

  // A trigger removes the tag with its last link.
  @Override
  public Mono<Void> detach(long companyId, long nodeId, long tagId) {
    Criteria linkOfTheTag = Criteria.where(ItemTag__.COMPANY_ID.name()).is(companyId)
        .and(ItemTag__.NODE_ID.name()).is(nodeId)
        .and(ItemTag__.TAG_ID.name()).is(tagId);

    return entityTemplate.delete(Query.query(linkOfTheTag), ItemTag.class)
        .then();
  }
}

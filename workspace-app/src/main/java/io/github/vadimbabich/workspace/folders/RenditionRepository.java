package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Blob__;
import io.github.vadimbabich.workspace.domain.CompanyWithPendingRendition;
import io.github.vadimbabich.workspace.domain.CompanyWithPendingRendition__;
import io.github.vadimbabich.workspace.domain.CurrentRendition;
import io.github.vadimbabich.workspace.domain.CurrentRendition__;
import io.github.vadimbabich.workspace.domain.Rendition;
import io.github.vadimbabich.workspace.domain.Rendition__;
import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.domain.Version__;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.relational.core.query.Update;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface RenditionRepository extends Repository<Rendition, Long>, RenditionQueries, RenditionUpdates {
}

interface RenditionQueries {

  Mono<List<Long>> companiesWithPendingRenditions();

  Mono<List<PendingThumbnail>> pendingThumbnailsIn(long companyId, int limit);

  Mono<ServedThumbnail> currentThumbnailOf(long companyId, long fileId);
}

@Component
class RenditionQueriesImpl implements RenditionQueries {

  private static final Logger LOG = LoggerFactory.getLogger(RenditionQueriesImpl.class);
  private static final EntityRef<Blob> SOURCE = Blob__.ENTITY.as("source_of_the_rendition");
  private static final EntityRef<Blob> THUMBNAIL_BYTES = Blob__.ENTITY.as("bytes_of_the_thumbnail");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  RenditionQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<List<Long>> companiesWithPendingRenditions() {
    FluentSelect<CompanyWithPendingRendition> companies = FluentSelect.from(CompanyWithPendingRendition__.ENTITY)
        .orderBy(CompanyWithPendingRendition__.COMPANY_ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "companiesWithPendingRenditions")
        .addKeyValue("sqlPreview", () -> renderer.render(companies).preview())
        .log("query");

    return executor.list(companies, row -> row.read(CompanyWithPendingRendition__.ENTITY).companyId());
  }

  @Override
  public Mono<List<PendingThumbnail>> pendingThumbnailsIn(long companyId, int limit) {
    Condition pendingThumbnail = Rendition__.COMPANY_ID.is(companyId)
        .and(Rendition__.KIND.is(Rendition.THUMBNAIL))
        .and(Rendition__.STATUS.is(Rendition.PENDING));
    FluentSelect<Rendition> longestQueuedFirst = FluentSelect.from(Rendition__.ENTITY)
        .join(Version__.ENTITY).on(isTheVersionOfTheRendition())
        .join(SOURCE).on(holdsTheBytesOfTheVersion())
        .alsoSelect(Version__.ENTITY)
        .alsoSelect(SOURCE)
        .where(pendingThumbnail)
        .orderBy(Rendition__.QUEUED_AT.asc(), Rendition__.ID.asc())
        .limit(limit);

    LOG.atDebug()
        .addKeyValue("queryName", "pendingThumbnailsIn")
        .addKeyValue("companyId", companyId)
        .addKeyValue("limit", limit)
        .addKeyValue("sqlPreview", () -> renderer.render(longestQueuedFirst).preview())
        .log("query");

    return executor.list(longestQueuedFirst, RenditionQueriesImpl::pendingThumbnailOf);
  }

  @Override
  public Mono<ServedThumbnail> currentThumbnailOf(long companyId, long fileId) {
    Condition readyThumbnailOfTheFile = CurrentRendition__.COMPANY_ID.is(companyId)
        .and(CurrentRendition__.NODE_ID.is(fileId))
        .and(CurrentRendition__.KIND.is(Rendition.THUMBNAIL))
        .and(CurrentRendition__.STATUS.is(Rendition.READY));
    FluentSelect<CurrentRendition> thumbnailWithItsBytes = FluentSelect.from(CurrentRendition__.ENTITY)
        .join(THUMBNAIL_BYTES).on(holdsTheBytesOfTheThumbnail())
        .alsoSelect(THUMBNAIL_BYTES)
        .where(readyThumbnailOfTheFile);

    LOG.atDebug()
        .addKeyValue("queryName", "currentThumbnailOf")
        .addKeyValue("fileId", fileId)
        .addKeyValue("sqlPreview", () -> renderer.render(thumbnailWithItsBytes).preview())
        .log("query");

    return executor.one(thumbnailWithItsBytes, RenditionQueriesImpl::servedThumbnailOf);
  }

  private static Condition holdsTheBytesOfTheThumbnail() {
    Condition sameBlob = Blob__.ID.of(THUMBNAIL_BYTES).eq(CurrentRendition__.BLOB_ID);
    Condition sameCompany = Blob__.COMPANY_ID.of(THUMBNAIL_BYTES).eq(CurrentRendition__.COMPANY_ID);

    return sameBlob.and(sameCompany);
  }

  private static ServedThumbnail servedThumbnailOf(ProjectedRow row) {
    CurrentRendition thumbnail = row.read(CurrentRendition__.ENTITY);

    return new ServedThumbnail(thumbnail.versionId(), row.read(THUMBNAIL_BYTES));
  }

  private static Condition isTheVersionOfTheRendition() {
    Condition sameVersion = Version__.ID.eq(Rendition__.VERSION_ID);
    Condition sameCompany = Version__.COMPANY_ID.eq(Rendition__.COMPANY_ID);

    return sameVersion.and(sameCompany);
  }

  private static Condition holdsTheBytesOfTheVersion() {
    Condition sameBlob = Blob__.ID.of(SOURCE).eq(Version__.BLOB_ID);
    Condition sameCompany = Blob__.COMPANY_ID.of(SOURCE).eq(Version__.COMPANY_ID);

    return sameBlob.and(sameCompany);
  }

  private static PendingThumbnail pendingThumbnailOf(ProjectedRow row) {
    Rendition rendition = row.read(Rendition__.ENTITY);
    Version version = row.read(Version__.ENTITY);
    Blob source = row.read(SOURCE);

    return new PendingThumbnail(rendition, version, source);
  }
}

interface RenditionUpdates {

  Mono<Boolean> makeReady(Rendition pendingRendition, long blobId, int width, int height);

  Mono<Void> fail(Rendition pendingRendition);

  Mono<Void> countAttempt(Rendition pendingRendition);

  Mono<Void> queueAgain(Rendition pendingRendition, Instant queuedAt);

  Mono<Void> restoreAttempts(Rendition pendingRendition);
}

// Every change requires a pending rendition: another instance may have finished it.
@Component
class RenditionUpdatesImpl implements RenditionUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  RenditionUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  @Override
  public Mono<Boolean> makeReady(Rendition pendingRendition, long blobId, int width, int height) {
    Update readyWithItsBytes = Update.update(Rendition__.STATUS.name(), Rendition.READY)
        .set(Rendition__.BLOB_ID.name(), blobId)
        .set(Rendition__.WIDTH.name(), width)
        .set(Rendition__.HEIGHT.name(), height);

    return entityTemplate.update(Query.query(stillPending(pendingRendition)), readyWithItsBytes, Rendition.class)
        .map(changedRows -> changedRows > 0);
  }

  @Override
  public Mono<Void> fail(Rendition pendingRendition) {
    Update failed = Update.update(Rendition__.STATUS.name(), Rendition.FAILED);

    return entityTemplate.update(Query.query(stillPending(pendingRendition)), failed, Rendition.class)
        .then();
  }

  @Override
  public Mono<Void> countAttempt(Rendition pendingRendition) {
    Update oneMoreAttempt = Update.update(Rendition__.ATTEMPTS.name(), pendingRendition.attempts() + 1);
    Criteria countedAsRead = stillPending(pendingRendition)
        .and(Rendition__.ATTEMPTS.name()).is(pendingRendition.attempts());

    return entityTemplate.update(Query.query(countedAsRead), oneMoreAttempt, Rendition.class)
        .then();
  }

  @Override
  public Mono<Void> queueAgain(Rendition pendingRendition, Instant queuedAt) {
    Update queuedAnew = Update.update(Rendition__.QUEUED_AT.name(), queuedAt);

    return entityTemplate.update(Query.query(stillPending(pendingRendition)), queuedAnew, Rendition.class)
        .then();
  }

  @Override
  public Mono<Void> restoreAttempts(Rendition pendingRendition) {
    Update attemptsAsRead = Update.update(Rendition__.ATTEMPTS.name(), pendingRendition.attempts());

    return entityTemplate.update(Query.query(stillPending(pendingRendition)), attemptsAsRead, Rendition.class)
        .then();
  }

  private static Criteria stillPending(Rendition pendingRendition) {
    return Criteria.where(Rendition__.COMPANY_ID.name()).is(pendingRendition.companyId())
        .and(Rendition__.ID.name()).is(pendingRendition.id())
        .and(Rendition__.STATUS.name()).is(Rendition.PENDING);
  }
}

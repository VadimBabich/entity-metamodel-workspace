package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.SortOrder;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import io.github.vadimbabich.workspace.domain.Version;
import io.github.vadimbabich.workspace.domain.Version__;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface VersionRepository extends Repository<Version, Long>, VersionQueries, VersionUpdates {
}

interface VersionQueries {

  Mono<Long> currentVersionOf(long companyId, long fileId);

  Mono<Version> currentOf(long companyId, long fileId);

  Mono<Page<VersionEntry>> newestFirst(long companyId, long fileId, Pageable pageRequest);
}

@Component
class VersionQueriesImpl implements VersionQueries {

  private static final Logger LOG = LoggerFactory.getLogger(VersionQueriesImpl.class);
  private static final EntityRef<AppUser> AUTHOR = AppUser__.ENTITY.as("author");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  VersionQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<Long> currentVersionOf(long companyId, long fileId) {
    return currentOf(companyId, fileId)
        .map(currentVersion -> Objects.requireNonNull(currentVersion.id()));
  }

  @Override
  public Mono<Version> currentOf(long companyId, long fileId) {
    FluentSelect<Version> versionsNewestFirst = FluentSelect.from(Version__.ENTITY)
        .where(versionsOf(companyId, fileId))
        .orderBy(newestFirstOrder());

    LOG.atDebug()
        .addKeyValue("queryName", "currentOf")
        .addKeyValue("fileId", fileId)
        .addKeyValue("sqlPreview", () -> renderer.render(versionsNewestFirst).preview())
        .log("query");

    return executor.first(versionsNewestFirst);
  }

  @Override
  public Mono<Page<VersionEntry>> newestFirst(long companyId, long fileId, Pageable pageRequest) {
    FluentSelect<Version> newestFirstWithAuthors = FluentSelect.from(Version__.ENTITY)
        .leftOuterJoin(AUTHOR).on(isTheAuthor())
        .alsoSelect(AUTHOR)
        .where(versionsOf(companyId, fileId))
        .orderBy(newestFirstOrder());

    LOG.atDebug()
        .addKeyValue("queryName", "newestFirst")
        .addKeyValue("fileId", fileId)
        .addKeyValue("page", pageRequest.getPageNumber())
        .addKeyValue("size", pageRequest.getPageSize())
        .addKeyValue("sqlPreview", () -> renderer.render(newestFirstWithAuthors).preview())
        .log("query");

    return executor.page(newestFirstWithAuthors, pageRequest, VersionQueriesImpl::versionEntryOf);
  }

  private static Condition versionsOf(long companyId, long fileId) {
    return Version__.COMPANY_ID.is(companyId)
        .and(Version__.NODE_ID.is(fileId));
  }

  private static SortOrder[] newestFirstOrder() {
    return new SortOrder[] {Version__.CREATED_AT.desc(), Version__.ID.desc()};
  }

  private static Condition isTheAuthor() {
    Condition sameSubject = AppUser__.SUB.of(AUTHOR).eq(Version__.AUTHOR);
    Condition sameCompany = AppUser__.COMPANY_ID.of(AUTHOR).eq(Version__.COMPANY_ID);

    return sameSubject.and(sameCompany);
  }

  private static VersionEntry versionEntryOf(ProjectedRow row) {
    Version version = row.read(Version__.ENTITY);
    Optional<ActorName> author = row.readProjectionOptional(AUTHOR, ActorName.class);

    return new VersionEntry(version, author);
  }
}

interface VersionUpdates {

  Mono<Void> add(Version newVersion);
}

@Component
class VersionUpdatesImpl implements VersionUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  VersionUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  // A trigger then gives the file the version's size and makes its author the last modifier.
  @Override
  public Mono<Void> add(Version newVersion) {
    return entityTemplate.insert(newVersion)
        .then();
  }
}

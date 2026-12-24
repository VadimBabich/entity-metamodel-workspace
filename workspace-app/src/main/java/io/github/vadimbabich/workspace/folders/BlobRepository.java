package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Blob__;
import io.github.vadimbabich.workspace.domain.CompanyWithUnusedBlob;
import io.github.vadimbabich.workspace.domain.CompanyWithUnusedBlob__;
import io.github.vadimbabich.workspace.domain.UnusedBlob;
import io.github.vadimbabich.workspace.domain.UnusedBlob__;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface BlobRepository extends Repository<Blob, Long>, BlobQueries, BlobUpdates {
}

interface BlobQueries {

  Mono<List<Long>> companiesWithUnusedBlobs();

  Mono<List<UnusedBlob>> unusedIn(long companyId, int limit);
}

@Component
class BlobQueriesImpl implements BlobQueries {

  private static final Logger LOG = LoggerFactory.getLogger(BlobQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  BlobQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<List<Long>> companiesWithUnusedBlobs() {
    FluentSelect<CompanyWithUnusedBlob> companies = FluentSelect.from(CompanyWithUnusedBlob__.ENTITY)
        .orderBy(CompanyWithUnusedBlob__.COMPANY_ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "companiesWithUnusedBlobs")
        .addKeyValue("sqlPreview", () -> renderer.render(companies).preview())
        .log("query");

    return executor.list(companies, row -> row.read(CompanyWithUnusedBlob__.ENTITY).companyId());
  }

  @Override
  public Mono<List<UnusedBlob>> unusedIn(long companyId, int limit) {
    FluentSelect<UnusedBlob> oldestFirst = FluentSelect.from(UnusedBlob__.ENTITY)
        .where(UnusedBlob__.COMPANY_ID.is(companyId))
        .orderBy(UnusedBlob__.BLOB_ID.asc())
        .limit(limit);

    LOG.atDebug()
        .addKeyValue("queryName", "unusedIn")
        .addKeyValue("companyId", companyId)
        .addKeyValue("limit", limit)
        .addKeyValue("sqlPreview", () -> renderer.render(oldestFirst).preview())
        .log("query");

    return executor.list(oldestFirst);
  }
}

interface BlobUpdates {

  Mono<Long> add(Blob newBlob);

  Mono<Boolean> delete(UnusedBlob unusedBlob);
}

@Component
class BlobUpdatesImpl implements BlobUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  BlobUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  @Override
  public Mono<Long> add(Blob newBlob) {
    return entityTemplate.insert(newBlob)
        .map(addedBlob -> Objects.requireNonNull(addedBlob.id()));
  }

  @Override
  public Mono<Boolean> delete(UnusedBlob unusedBlob) {
    Criteria theBlob = Criteria.where(Blob__.COMPANY_ID.name()).is(unusedBlob.companyId())
        .and(Blob__.ID.name()).is(unusedBlob.blobId());

    return entityTemplate.delete(Query.query(theBlob), Blob.class)
        .map(deletedRows -> deletedRows > 0);
  }
}

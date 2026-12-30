package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.CompanyStorage;
import io.github.vadimbabich.workspace.domain.CompanyStorage__;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.relational.core.query.Update;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface CompanyStorageRepository
    extends Repository<CompanyStorage, Long>, CompanyStorageQueries, CompanyStorageUpdates {
}

interface CompanyStorageQueries {

  Mono<CompanyStorage> storageOf(long companyId);
}

interface CompanyStorageUpdates {

  /** Fails with a duplicate key when another transaction adds the company's row meanwhile. */
  Mono<Void> setLimit(long companyId, @Nullable Long limitBytes, String setter);
}

@Component
class CompanyStorageQueriesImpl implements CompanyStorageQueries {

  private static final Logger LOG = LoggerFactory.getLogger(CompanyStorageQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  CompanyStorageQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<CompanyStorage> storageOf(long companyId) {
    FluentSelect<CompanyStorage> storageOfTheCompany = FluentSelect.from(CompanyStorage__.ENTITY)
        .where(CompanyStorage__.COMPANY_ID.is(companyId));

    LOG.atDebug()
        .addKeyValue("queryName", "storageOf")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(storageOfTheCompany).preview())
        .log("query");

    return executor.one(storageOfTheCompany);
  }
}

@Component
class CompanyStorageUpdatesImpl implements CompanyStorageUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  CompanyStorageUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  // The used bytes and the time of the change are the database's to write.
  @Override
  public Mono<Void> setLimit(long companyId, @Nullable Long limitBytes, String setter) {
    Criteria storageOfTheCompany = Criteria.where(CompanyStorage__.COMPANY_ID.name()).is(companyId);
    Update newLimit = Update.update(CompanyStorage__.LIMIT_BYTES.name(), limitBytes)
        .set(CompanyStorage__.CHANGED_BY.name(), setter);
    CompanyStorage newRow = new CompanyStorage(companyId, 0, limitBytes, setter, null);

    return entityTemplate.update(Query.query(storageOfTheCompany), newLimit, CompanyStorage.class)
        .filter(changedRows -> changedRows == 0)
        .flatMap(_ -> entityTemplate.insert(newRow))
        .then();
  }
}

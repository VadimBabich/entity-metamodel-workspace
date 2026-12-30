package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.TrashedUsage;
import io.github.vadimbabich.workspace.domain.TrashedUsage__;
import java.util.Collection;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface TrashedUsageRepository extends Repository<TrashedUsage, String>, TrashedUsageQueries {
}

interface TrashedUsageQueries {

  Mono<Long> trashedBytesOf(long companyId);

  /** Holds no entry for a user with nothing in the trash. */
  Mono<Map<String, Long>> trashedBytesOf(long companyId, Collection<String> subjects);
}

@Component
class TrashedUsageQueriesImpl implements TrashedUsageQueries {

  private static final Logger LOG = LoggerFactory.getLogger(TrashedUsageQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  TrashedUsageQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  // Added up here because the typed API has no sum.
  @Override
  public Mono<Long> trashedBytesOf(long companyId) {
    FluentSelect<TrashedUsage> trashOfTheCompany = FluentSelect.from(TrashedUsage__.ENTITY)
        .where(TrashedUsage__.COMPANY_ID.is(companyId));

    LOG.atDebug()
        .addKeyValue("queryName", "trashedBytesOf")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(trashOfTheCompany).preview())
        .log("query");

    return executor.all(trashOfTheCompany)
        .map(TrashedUsage::trashedBytes)
        .reduce(0L, Long::sum);
  }

  // One query for all users: each walks the company's whole trash, however few it names.
  @Override
  public Mono<Map<String, Long>> trashedBytesOf(long companyId, Collection<String> subjects) {
    FluentSelect<TrashedUsage> trashOfTheUsers = FluentSelect.from(TrashedUsage__.ENTITY)
        .where(TrashedUsage__.COMPANY_ID.is(companyId).and(TrashedUsage__.AUTHOR.in(subjects)));

    LOG.atDebug()
        .addKeyValue("queryName", "trashedBytesOf")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(trashOfTheUsers).preview())
        .log("query");

    return executor.all(trashOfTheUsers)
        .collectMap(TrashedUsage::author, TrashedUsage::trashedBytes);
  }
}

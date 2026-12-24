package io.github.vadimbabich.workspace.directory;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.InactiveUser;
import io.github.vadimbabich.workspace.domain.InactiveUser__;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

public interface InactiveUserRepository
    extends ReactiveCrudRepository<InactiveUser, Long>, InactiveUserQueries, InactiveUserUpdates {
}

interface InactiveUserQueries {

  Mono<Boolean> isMarked(long companyId, String sub);
}

@Component
class InactiveUserQueriesImpl implements InactiveUserQueries {

  private static final Logger LOG = LoggerFactory.getLogger(InactiveUserQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  InactiveUserQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<Boolean> isMarked(long companyId, String sub) {
    FluentSelect<InactiveUser> markOfTheUser = FluentSelect.from(InactiveUser__.ENTITY)
        .where(InactiveUser__.COMPANY_ID.is(companyId).and(InactiveUser__.SUB.is(sub)));

    LOG.atDebug()
        .addKeyValue("queryName", "isMarked")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(markOfTheUser).preview())
        .log("query");

    return executor.exists(markOfTheUser);
  }
}

interface InactiveUserUpdates {

  Mono<Void> unmark(long companyId, String sub);
}

@Component
class InactiveUserUpdatesImpl implements InactiveUserUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  InactiveUserUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  @Override
  public Mono<Void> unmark(long companyId, String sub) {
    Query markOfTheUser = Query.query(Criteria.where(InactiveUser__.COMPANY_ID.name()).is(companyId)
        .and(InactiveUser__.SUB.name()).is(sub));

    return entityTemplate.delete(markOfTheUser, InactiveUser.class).then();
  }
}

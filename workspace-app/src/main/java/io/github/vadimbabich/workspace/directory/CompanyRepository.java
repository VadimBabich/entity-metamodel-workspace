package io.github.vadimbabich.workspace.directory;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.Company;
import io.github.vadimbabich.workspace.domain.Company__;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

public interface CompanyRepository extends Repository<Company, Long>, CompanyQueries {
}

interface CompanyQueries {

  Mono<Company> withAlias(String alias);

  Mono<List<Long>> companyIds();
}

@Component
class CompanyQueriesImpl implements CompanyQueries {

  private static final Logger LOG = LoggerFactory.getLogger(CompanyQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  CompanyQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<Company> withAlias(String alias) {
    FluentSelect<Company> companyWithAlias = FluentSelect.from(Company__.ENTITY)
        .where(Company__.ALIAS.is(alias));

    LOG.atDebug()
        .addKeyValue("queryName", "withAlias")
        .addKeyValue("sqlPreview", () -> renderer.render(companyWithAlias).preview())
        .log("query");

    return executor.one(companyWithAlias);
  }

  @Override
  public Mono<List<Long>> companyIds() {
    FluentSelect<Company> companiesInOrder = FluentSelect.from(Company__.ENTITY)
        .orderBy(Company__.ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "companyIds")
        .addKeyValue("sqlPreview", () -> renderer.render(companiesInOrder).preview())
        .log("query");

    return executor.list(companiesInOrder, row -> Objects.requireNonNull(row.read(Company__.ENTITY).id()));
  }
}

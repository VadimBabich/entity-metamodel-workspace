package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.CompanyStorageFigures;
import io.github.vadimbabich.workspace.domain.CompanyStorageFigures__;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface CompanyStorageFiguresRepository
    extends Repository<CompanyStorageFigures, Long>, CompanyStorageFiguresQueries {
}

interface CompanyStorageFiguresQueries {

  Mono<List<CompanyStorageFigures>> figuresOfEveryCompany();
}

@Component
class CompanyStorageFiguresQueriesImpl implements CompanyStorageFiguresQueries {

  private static final Logger LOG = LoggerFactory.getLogger(CompanyStorageFiguresQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  CompanyStorageFiguresQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<List<CompanyStorageFigures>> figuresOfEveryCompany() {
    FluentSelect<CompanyStorageFigures> figuresInOrder = FluentSelect.from(CompanyStorageFigures__.ENTITY)
        .orderBy(CompanyStorageFigures__.COMPANY_ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "figuresOfEveryCompany")
        .addKeyValue("sqlPreview", () -> renderer.render(figuresInOrder).preview())
        .log("query");

    return executor.all(figuresInOrder).collectList();
  }
}

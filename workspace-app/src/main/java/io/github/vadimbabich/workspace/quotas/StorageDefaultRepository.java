package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.StorageDefault;
import io.github.vadimbabich.workspace.domain.StorageDefault__;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface StorageDefaultRepository extends Repository<StorageDefault, Boolean>, StorageDefaultQueries {
}

interface StorageDefaultQueries {

  Mono<StorageDefault> defaultLimits();
}

@Component
class StorageDefaultQueriesImpl implements StorageDefaultQueries {

  private static final Logger LOG = LoggerFactory.getLogger(StorageDefaultQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  StorageDefaultQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<StorageDefault> defaultLimits() {
    FluentSelect<StorageDefault> theOneRow = FluentSelect.from(StorageDefault__.ENTITY);

    LOG.atDebug()
        .addKeyValue("queryName", "defaultLimits")
        .addKeyValue("sqlPreview", () -> renderer.render(theOneRow).preview())
        .log("query");

    return executor.one(theOneRow);
  }
}

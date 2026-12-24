package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.ReferencedStorageKey;
import io.github.vadimbabich.workspace.domain.ReferencedStorageKey__;
import java.util.Collection;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface StorageKeyRepository extends Repository<ReferencedStorageKey, String>, StorageKeyQueries {
}

interface StorageKeyQueries {

  Mono<List<String>> namedByARowAmong(Collection<String> storageKeys);

  Mono<List<ReferencedStorageKey>> namedAfter(long blobId, int limit);
}

@Component
class StorageKeyQueriesImpl implements StorageKeyQueries {

  private static final Logger LOG = LoggerFactory.getLogger(StorageKeyQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  StorageKeyQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<List<String>> namedByARowAmong(Collection<String> storageKeys) {
    FluentSelect<ReferencedStorageKey> namedKeys = FluentSelect.from(ReferencedStorageKey__.ENTITY)
        .where(ReferencedStorageKey__.STORAGE_KEY.in(storageKeys));

    LOG.atDebug()
        .addKeyValue("queryName", "namedByARowAmong")
        .addKeyValue("sqlPreview", () -> renderer.render(namedKeys).preview())
        .log("query");

    return executor.list(namedKeys, row -> row.read(ReferencedStorageKey__.ENTITY).storageKey());
  }

  @Override
  public Mono<List<ReferencedStorageKey>> namedAfter(long blobId, int limit) {
    FluentSelect<ReferencedStorageKey> nextKeys = FluentSelect.from(ReferencedStorageKey__.ENTITY)
        .where(ReferencedStorageKey__.BLOB_ID.gt(blobId))
        .orderBy(ReferencedStorageKey__.BLOB_ID.asc())
        .limit(limit);

    LOG.atDebug()
        .addKeyValue("queryName", "namedAfter")
        .addKeyValue("limit", limit)
        .addKeyValue("sqlPreview", () -> renderer.render(nextKeys).preview())
        .log("query");

    return executor.list(nextKeys);
  }
}

package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import io.github.vadimbabich.workspace.domain.UserStorage;
import io.github.vadimbabich.workspace.domain.UserStorage__;
import io.github.vadimbabich.workspace.query.ActorConditions;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.relational.core.query.Update;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface UserStorageRepository
    extends Repository<UserStorage, String>, UserStorageQueries, UserStorageUpdates {
}

interface UserStorageQueries {

  Mono<UserStorage> storageOf(long companyId, String sub);

  Mono<Slice<CountedUser>> largestFirst(long companyId, Pageable pageRequest);
}

interface UserStorageUpdates {

  /** Fails with a duplicate key when another transaction adds the user's row meanwhile. */
  Mono<Void> setLimit(long companyId, String sub, @Nullable Long limitBytes, String setter);
}

@Component
class UserStorageQueriesImpl implements UserStorageQueries {

  private static final Logger LOG = LoggerFactory.getLogger(UserStorageQueriesImpl.class);
  private static final EntityRef<AppUser> KNOWN_USER = AppUser__.ENTITY.as("known_user");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  UserStorageQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<UserStorage> storageOf(long companyId, String sub) {
    FluentSelect<UserStorage> storageOfTheUser = FluentSelect.from(UserStorage__.ENTITY)
        .where(UserStorage__.COMPANY_ID.is(companyId).and(UserStorage__.SUB.is(sub)));

    LOG.atDebug()
        .addKeyValue("queryName", "storageOf")
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(storageOfTheUser).preview())
        .log("query");

    return executor.one(storageOfTheUser);
  }

  // Sorts all of the company's users: an index on the used bytes would have to follow every charge.
  @Override
  public Mono<Slice<CountedUser>> largestFirst(long companyId, Pageable pageRequest) {
    FluentSelect<UserStorage> largestFirstWithNames = FluentSelect.from(UserStorage__.ENTITY)
        .leftOuterJoin(KNOWN_USER)
        .on(ActorConditions.isTheUser(KNOWN_USER, UserStorage__.SUB, UserStorage__.COMPANY_ID))
        .alsoSelect(KNOWN_USER)
        .where(UserStorage__.COMPANY_ID.is(companyId))
        .orderBy(UserStorage__.USED_BYTES.desc(), UserStorage__.SUB.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "largestFirst")
        .addKeyValue("companyId", companyId)
        .addKeyValue("page", pageRequest.getPageNumber())
        .addKeyValue("size", pageRequest.getPageSize())
        .addKeyValue("sqlPreview", () -> renderer.render(largestFirstWithNames).preview())
        .log("query");

    return executor.slice(largestFirstWithNames, pageRequest, UserStorageQueriesImpl::countedUserOf);
  }

  private static CountedUser countedUserOf(ProjectedRow row) {
    UserStorage storage = row.read(UserStorage__.ENTITY);
    Optional<ActorName> name = row.readProjectionOptional(KNOWN_USER, ActorName.class);

    return new CountedUser(storage, name);
  }
}

@Component
class UserStorageUpdatesImpl implements UserStorageUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  UserStorageUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  // The used bytes and the time of the change are the database's to write.
  @Override
  public Mono<Void> setLimit(long companyId, String sub, @Nullable Long limitBytes, String setter) {
    Criteria storageOfTheUser = Criteria.where(UserStorage__.COMPANY_ID.name()).is(companyId)
        .and(UserStorage__.SUB.name()).is(sub);
    Update newLimit = Update.update(UserStorage__.LIMIT_BYTES.name(), limitBytes)
        .set(UserStorage__.CHANGED_BY.name(), setter);
    UserStorage newRow = new UserStorage(sub, companyId, 0, limitBytes, setter, null);

    return entityTemplate.update(Query.query(storageOfTheUser), newLimit, UserStorage.class)
        .filter(changedRows -> changedRows == 0)
        .flatMap(_ -> entityTemplate.insert(newRow))
        .then();
  }
}

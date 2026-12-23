package io.github.vadimbabich.workspace.operations;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.CompanyWithPendingOperation;
import io.github.vadimbabich.workspace.domain.CompanyWithPendingOperation__;
import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.domain.Operation__;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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

interface OperationRepository extends Repository<Operation, Long>, OperationQueries, OperationUpdates {
}

interface OperationQueries {

  Mono<Operation> startedBy(long companyId, String creator, long operationId, Instant finishedAfter);

  Mono<List<Operation>> oldestPendingIn(long companyId, int limit);

  Mono<List<Long>> companiesWithPendingOperations();
}

@Component
class OperationQueriesImpl implements OperationQueries {

  private static final Logger LOG = LoggerFactory.getLogger(OperationQueriesImpl.class);

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  OperationQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<Operation> startedBy(long companyId, String creator, long operationId, Instant finishedAfter) {
    Condition pendingOrFinishedLately = Operation__.FINISHED_AT.isNull()
        .or(Operation__.FINISHED_AT.gt(finishedAfter));
    Condition startedByTheCreator = Operation__.COMPANY_ID.is(companyId)
        .and(Operation__.ID.is(operationId))
        .and(Operation__.CREATED_BY.is(creator));
    FluentSelect<Operation> readableOperation = FluentSelect.from(Operation__.ENTITY)
        .where(startedByTheCreator.and(pendingOrFinishedLately));

    LOG.atDebug()
        .addKeyValue("queryName", "startedBy")
        .addKeyValue("operationId", operationId)
        .addKeyValue("sqlPreview", () -> renderer.render(readableOperation).preview())
        .log("query");

    return executor.one(readableOperation);
  }

  @Override
  public Mono<List<Operation>> oldestPendingIn(long companyId, int limit) {
    Condition pendingInTheCompany = Operation__.COMPANY_ID.is(companyId)
        .and(Operation__.STATE.is(Operation.PENDING));
    FluentSelect<Operation> oldestPending = FluentSelect.from(Operation__.ENTITY)
        .where(pendingInTheCompany)
        .orderBy(Operation__.ID.asc())
        .limit(limit);

    LOG.atDebug()
        .addKeyValue("queryName", "oldestPendingIn")
        .addKeyValue("companyId", companyId)
        .addKeyValue("limit", limit)
        .addKeyValue("sqlPreview", () -> renderer.render(oldestPending).preview())
        .log("query");

    return executor.list(oldestPending);
  }

  @Override
  public Mono<List<Long>> companiesWithPendingOperations() {
    FluentSelect<CompanyWithPendingOperation> companiesWithWork =
        FluentSelect.from(CompanyWithPendingOperation__.ENTITY)
            .orderBy(CompanyWithPendingOperation__.COMPANY_ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "companiesWithPendingOperations")
        .addKeyValue("sqlPreview", () -> renderer.render(companiesWithWork).preview())
        .log("query");

    return executor.list(companiesWithWork, row -> row.read(CompanyWithPendingOperation__.ENTITY).companyId());
  }
}

interface OperationUpdates {

  Mono<Long> insert(Operation pendingOperation);

  Mono<Void> succeed(long companyId, long operationId, Instant finishedAt);

  Mono<Void> fail(long companyId, long operationId, @Nullable String problemCode, Instant finishedAt);

  Mono<Long> removeFinishedBefore(long companyId, Instant finishedBefore);
}

@Component
class OperationUpdatesImpl implements OperationUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  OperationUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  @Override
  public Mono<Long> insert(Operation pendingOperation) {
    return entityTemplate.insert(pendingOperation)
        .map(insertedOperation -> Objects.requireNonNull(insertedOperation.id()));
  }

  @Override
  public Mono<Void> succeed(long companyId, long operationId, Instant finishedAt) {
    return finished(companyId, operationId, finalStateAndTime(Operation.SUCCEEDED, finishedAt));
  }

  @Override
  public Mono<Void> fail(long companyId, long operationId, @Nullable String problemCode, Instant finishedAt) {
    Update failureAndTime = finalStateAndTime(Operation.FAILED, finishedAt)
        .set(Operation__.PROBLEM_CODE.name(), problemCode);

    return finished(companyId, operationId, failureAndTime);
  }

  @Override
  public Mono<Long> removeFinishedBefore(long companyId, Instant finishedBefore) {
    Criteria finishedLongAgo = Criteria.where(Operation__.COMPANY_ID.name()).is(companyId)
        .and(Operation__.FINISHED_AT.name()).lessThan(finishedBefore);

    return entityTemplate.delete(Query.query(finishedLongAgo), Operation.class);
  }

  // Only while pending: another instance may have finished it meanwhile.
  private Mono<Void> finished(long companyId, long operationId, Update finalStateAndTime) {
    Criteria pendingOperation = Criteria.where(Operation__.COMPANY_ID.name()).is(companyId)
        .and(Operation__.ID.name()).is(operationId)
        .and(Operation__.STATE.name()).is(Operation.PENDING);

    return entityTemplate.update(Query.query(pendingOperation), finalStateAndTime, Operation.class)
        .then();
  }

  private static Update finalStateAndTime(String finalState, Instant finishedAt) {
    return Update.update(Operation__.STATE.name(), finalState)
        .set(Operation__.FINISHED_AT.name(), finishedAt);
  }
}

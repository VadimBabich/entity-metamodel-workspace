package io.github.vadimbabich.workspace.operations;

import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

/** Work accepted with 202 and finished by a job. Only the caller who asked may read it. */
@Service
public class OperationService {

  private final OperationRepository operations;
  private final OperationProperties properties;
  private final Clock clock;

  OperationService(OperationRepository operations, OperationProperties properties, Clock clock) {
    this.operations = operations;
    this.properties = properties;
    this.clock = clock;
  }

  /** Also removes the company's expired operations, so no job has to visit every company for them. */
  @Transactional
  public Mono<Operation> acceptPurgeOf(Caller caller, PurgeableItem trashedItem) {
    Operation pendingPurge = Operation.pendingPurgeOf(
        caller.companyId(), trashedItem.nodeId(), trashedItem.trashedAt(), caller.sub());

    return operations.removeFinishedBefore(caller.companyId(), endOfRetention())
        .then(operations.insert(pendingPurge))
        .flatMap(operationId -> startedBy(caller, operationId));
  }

  @Transactional(readOnly = true)
  public Mono<Operation> startedBy(Caller caller, long operationId) {
    return operations.startedBy(caller.companyId(), caller.sub(), operationId, endOfRetention())
        .switchIfEmpty(Mono.error(() -> new ProblemConditionException(ProblemCondition.OPERATION_NOT_FOUND)));
  }

  @Transactional(readOnly = true)
  public Mono<List<Long>> companiesWithPendingOperations() {
    return operations.companiesWithPendingOperations();
  }

  /** Must run for a party of the company: row security hides the operations from any other. */
  @Transactional(readOnly = true)
  public Mono<List<Operation>> oldestPendingIn(long companyId, int limit) {
    return operations.oldestPendingIn(companyId, limit);
  }

  @Transactional
  public Mono<Void> succeeded(Operation pendingOperation) {
    return operations.succeed(pendingOperation.companyId(), idOf(pendingOperation), clock.instant());
  }

  /** Fails with the problem the same request would meet now. */
  @Transactional
  public Mono<Void> refused(Operation pendingOperation, ProblemCondition refusal) {
    return operations.fail(pendingOperation.companyId(), idOf(pendingOperation), refusal.code(), clock.instant());
  }

  /** Fails without a problem type, because the request was not the cause. */
  @Transactional
  public Mono<Void> brokeDown(Operation pendingOperation) {
    return operations.fail(pendingOperation.companyId(), idOf(pendingOperation), null, clock.instant());
  }

  private Instant endOfRetention() {
    return clock.instant().minus(properties.retention());
  }

  private static long idOf(Operation operation) {
    return Objects.requireNonNull(operation.id());
  }
}

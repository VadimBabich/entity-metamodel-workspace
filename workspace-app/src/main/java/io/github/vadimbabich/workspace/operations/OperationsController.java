package io.github.vadimbabich.workspace.operations;

import io.github.vadimbabich.workspace.contract.api.OperationsApi;
import io.github.vadimbabich.workspace.contract.model.Operation;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
class OperationsController implements OperationsApi {

  private final OperationService operations;

  OperationsController(OperationService operations) {
    this.operations = operations;
  }

  @Override
  public Mono<Operation> getOperation(String operationId, ServerWebExchange exchange) {
    long storedOperationId = WireIdentifiers.storedIdOf(
        operationId, () -> new ProblemConditionException(ProblemCondition.OPERATION_NOT_FOUND));

    return Caller.current()
        .flatMap(caller -> operations.startedBy(caller, storedOperationId))
        .map(OperationRepresentations::of);
  }
}

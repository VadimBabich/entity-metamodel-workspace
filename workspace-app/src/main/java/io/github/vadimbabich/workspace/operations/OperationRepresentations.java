package io.github.vadimbabich.workspace.operations;

import io.github.vadimbabich.workspace.contract.api.OperationsApi;
import io.github.vadimbabich.workspace.contract.model.Operation;
import io.github.vadimbabich.workspace.contract.model.OperationKind;
import io.github.vadimbabich.workspace.contract.model.OperationState;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;

public final class OperationRepresentations {

  private OperationRepresentations() {
  }

  /** Also points the response's Location at the operation. */
  public static Operation accepted(
      io.github.vadimbabich.workspace.domain.Operation pendingOperation, ServerWebExchange exchange) {
    Operation operation = of(pendingOperation);
    URI location = UriComponentsBuilder.fromPath(OperationsApi.PATH_GET_OPERATION).build(operation.getId());

    exchange.getResponse().getHeaders().setLocation(location);

    return operation;
  }

  static Operation of(io.github.vadimbabich.workspace.domain.Operation storedOperation) {
    long storedId = Objects.requireNonNull(storedOperation.id());
    Instant createdAt = Objects.requireNonNull(storedOperation.createdAt());
    OperationKind kind = OperationKind.fromValue(storedOperation.kind().toUpperCase(Locale.ROOT));
    OperationState state = OperationState.fromValue(storedOperation.state().toUpperCase(Locale.ROOT));

    Operation operation = new Operation(
        WireIdentifiers.wireFormOf(storedId),
        kind,
        state,
        WireIdentifiers.wireFormOf(storedOperation.itemId()),
        createdAt.atOffset(ZoneOffset.UTC));

    if (storedOperation.finishedAt() != null) {
      operation.setFinishedAt(storedOperation.finishedAt().atOffset(ZoneOffset.UTC));
    }

    if (storedOperation.problemCode() != null) {
      operation.setProblemType(ProblemCondition.typeOfCode(storedOperation.problemCode()));
    }

    return operation;
  }
}

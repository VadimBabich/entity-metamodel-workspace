package io.github.vadimbabich.workspace.config;

import org.springframework.data.r2dbc.core.StatementMapper;
import org.springframework.data.relational.core.mapping.RelationalMappingContext;
import org.springframework.data.relational.core.mapping.RelationalPersistentEntity;
import org.springframework.data.relational.core.query.CriteriaDefinition;
import org.springframework.data.relational.core.sql.LockMode;
import org.springframework.data.relational.core.sql.SqlIdentifier;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.PreparedOperation;
import reactor.core.publisher.Mono;

public class RowLocks {

  private final DatabaseClient databaseClient;
  private final StatementMapper statementMapper;
  private final RelationalMappingContext mappingContext;

  RowLocks(DatabaseClient databaseClient, StatementMapper statementMapper, RelationalMappingContext mappingContext) {
    this.databaseClient = databaseClient;
    this.statementMapper = statementMapper;
    this.mappingContext = mappingContext;
  }

  public Mono<Boolean> sharedOn(Class<?> entityType, CriteriaDefinition rows) {
    return heldOn(entityType, rows, LockMode.PESSIMISTIC_READ);
  }

  public Mono<Boolean> exclusiveOn(Class<?> entityType, CriteriaDefinition rows) {
    return heldOn(entityType, rows, LockMode.PESSIMISTIC_WRITE);
  }

  private Mono<Boolean> heldOn(Class<?> entityType, CriteriaDefinition rows, LockMode lockMode) {
    RelationalPersistentEntity<?> entity = mappingContext.getRequiredPersistentEntity(entityType);
    SqlIdentifier table = entity.getQualifiedTableName();
    SqlIdentifier identifierColumn = entity.getRequiredIdProperty().getColumnName();

    StatementMapper.TypedStatementMapper<?> statements = statementMapper.forType(entityType);
    StatementMapper.SelectSpec lockedRows = statements.createSelect(table)
        .withProjection(identifierColumn)
        .withCriteria(rows)
        .lock(lockMode);

    PreparedOperation<?> lockingSelect = statements.getMappedObject(lockedRows);

    return databaseClient.sql(lockingSelect)
        .fetch()
        .first()
        .hasElement();
  }
}

package io.github.vadimbabich.workspace.config;

import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.r2dbc.spi.ConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.r2dbc.convert.R2dbcConverter;
import org.springframework.data.r2dbc.core.StatementMapper;
import org.springframework.data.r2dbc.dialect.DialectResolver;
import org.springframework.data.r2dbc.dialect.R2dbcDialect;
import org.springframework.data.relational.core.mapping.RelationalMappingContext;
import org.springframework.r2dbc.core.DatabaseClient;

@Configuration(proxyBeanMethods = false)
class QueryConfiguration {

  // A bean of its own, so previews render as the executor's queries do. The executor adds LIMIT and OFFSET later, so
  // a page's preview lacks them.
  @Bean
  QueryRenderer queryRenderer(RelationalMappingContext mappingContext, ConnectionFactory connectionFactory) {
    R2dbcDialect dialect = DialectResolver.getDialect(connectionFactory);

    return new QueryRenderer(mappingContext, dialect);
  }

  // Renderer and converter must share one mapping context, or projected columns are read back under other names.
  @Bean
  MetamodelQueryExecutor metamodelQueryExecutor(
      DatabaseClient databaseClient,
      QueryRenderer queryRenderer,
      R2dbcConverter converter) {

    return new MetamodelQueryExecutor(databaseClient, queryRenderer, converter);
  }

  @Bean
  CompanyLocks companyLocks(DatabaseClient databaseClient) {
    return new CompanyLocks(databaseClient);
  }

  @Bean
  JobLocks jobLocks(DatabaseClient databaseClient) {
    return new JobLocks(databaseClient);
  }

  @Bean
  StorageCounterRepair storageCounterRepair(DatabaseClient databaseClient) {
    return new StorageCounterRepair(databaseClient);
  }

  @Bean
  AuditFunctions auditFunctions(DatabaseClient databaseClient) {
    return new AuditFunctions(databaseClient);
  }

  @Bean
  RowLocks rowLocks(
      DatabaseClient databaseClient,
      ConnectionFactory connectionFactory,
      R2dbcConverter converter,
      RelationalMappingContext mappingContext) {
    R2dbcDialect dialect = DialectResolver.getDialect(connectionFactory);
    StatementMapper statementMapper = StatementMapper.create(dialect, converter);

    return new RowLocks(databaseClient, statementMapper, mappingContext);
  }
}

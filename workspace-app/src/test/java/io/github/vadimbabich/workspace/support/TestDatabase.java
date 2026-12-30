package io.github.vadimbabich.workspace.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * PostgreSQL for the shared test context, from the local stack's image and role script. The application connects as
 * the application role and Flyway as the migration role; the superuser only runs the role script.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestDatabase {

  public static final String APPLICATION_ROLE = "workspace_app";
  public static final String MIGRATION_ROLE = "workspace_migrator";

  static final String APPLICATION_PASSWORD = "workspace-app-local-development-password";
  public static final String MIGRATION_PASSWORD = "workspace-migrator-local-development-password";

  /**
   * The application's connection options with a shorter statement timeout, so that a test of a stuck read waits
   * seconds, not the deployed 20. {@code DatabaseOptionsTest} keeps the rest equal to {@code application.yaml}.
   */
  public static final String APPLICATION_OPTIONS =
      "pg_trgm.word_similarity_threshold=0.4;statement_timeout=5s;idle_in_transaction_session_timeout=5min";

  private static final String ROLE_SCRIPT = "../deploy/compose/postgres/initdb/01-roles.sql";
  private static final String CONTAINER_INIT_DIRECTORY = "/docker-entrypoint-initdb.d/";

  @Bean
  PostgreSQLContainer postgres() {
    MountableFile roleScript = MountableFile.forHostPath(ROLE_SCRIPT);

    return new PostgreSQLContainer(ComposeImages.imageOf("postgres"))
        .withCopyFileToContainer(roleScript, CONTAINER_INIT_DIRECTORY + "01-roles.sql");
  }

  @Bean
  DynamicPropertyRegistrar databaseIdentities(PostgreSQLContainer postgres) {
    return registry -> {
      registry.add("spring.r2dbc.url", () -> r2dbcUrlOf(postgres));
      registry.add("spring.r2dbc.username", () -> APPLICATION_ROLE);
      registry.add("spring.r2dbc.password", () -> APPLICATION_PASSWORD);
      registry.add("spring.r2dbc.properties.options", () -> APPLICATION_OPTIONS);
      registry.add("spring.flyway.url", postgres::getJdbcUrl);
      registry.add("spring.flyway.user", () -> MIGRATION_ROLE);
      registry.add("spring.flyway.password", () -> MIGRATION_PASSWORD);
    };
  }

  @Bean
  FixtureDatabase fixtureDatabase(PostgreSQLContainer postgres) {
    return new FixtureDatabase(r2dbcUrlOf(postgres));
  }

  @Bean
  CallerDatabase callerDatabase(PostgreSQLContainer postgres) {
    return new CallerDatabase(r2dbcUrlOf(postgres));
  }

  /** The fixtures of another database in the same container, which must exist. */
  public static FixtureDatabase fixturesOf(PostgreSQLContainer postgres, String databaseName) {
    return new FixtureDatabase("r2dbc:" + addressOf(postgres, databaseName));
  }

  public static String jdbcUrlOf(PostgreSQLContainer postgres, String databaseName) {
    return "jdbc:" + addressOf(postgres, databaseName);
  }

  private static String r2dbcUrlOf(PostgreSQLContainer postgres) {
    return "r2dbc:" + addressOf(postgres, postgres.getDatabaseName());
  }

  private static String addressOf(PostgreSQLContainer postgres, String databaseName) {
    String hostAndPort = postgres.getHost() + ":" + postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT);

    return "postgresql://" + hostAndPort + "/" + databaseName;
  }
}

package io.github.vadimbabich.workspace.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.tracing.Tracer;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.R2dbcDataIntegrityViolationException;
import io.r2dbc.spi.R2dbcException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("A failed commit")
class CallerSettingsTransactionManagerTest {

  private final CallerSettingsTransactionManager transactionManager = new CallerSettingsTransactionManager(
      mock(ConnectionFactory.class), mock(CallerSettingsSource.class), mock(Tracer.class),
      JsonMapper.builder().build());

  @Test
  @DisplayName("that no storage limit refused is reported as Spring reports it")
  void anotherFailureIsReportedAsSpringReportsIt() {
    R2dbcException brokenConstraint = new R2dbcDataIntegrityViolationException("a constraint is broken", "23503");

    assertThat(transactionManager.translateException("R2DBC commit", brokenConstraint))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasCause(brokenConstraint);
  }
}

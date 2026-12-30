package io.github.vadimbabich.workspace.support;

import static org.assertj.core.api.Assertions.assertThat;

import io.r2dbc.spi.R2dbcException;
import java.util.function.Consumer;
import org.springframework.core.NestedExceptionUtils;

public final class SqlStates {

  public static final String INSUFFICIENT_PRIVILEGE = "42501";
  public static final String INVALID_PARAMETER_VALUE = "22023";
  public static final String FOREIGN_KEY_VIOLATION = "23503";
  public static final String RESTRICT_VIOLATION = "23001";
  public static final String UNIQUE_VIOLATION = "23505";
  public static final String CHECK_VIOLATION = "23514";
  public static final String DEADLOCK_DETECTED = "40P01";
  public static final String LOCK_NOT_AVAILABLE = "55P03";
  public static final String RAISED_EXCEPTION = "P0001";
  public static final String CHANGE_WITHOUT_AN_ACTOR = "AU001";
  public static final String STORAGE_LIMIT_REACHED = "QT001";

  private SqlStates() {
  }

  public static Consumer<Throwable> refusedWith(String expectedSqlState) {
    return refusal -> {
      Throwable databaseError = NestedExceptionUtils.getMostSpecificCause(refusal);

      assertThat(databaseError).isInstanceOf(R2dbcException.class);
      assertThat(((R2dbcException) databaseError).getSqlState()).isEqualTo(expectedSqlState);
    };
  }
}

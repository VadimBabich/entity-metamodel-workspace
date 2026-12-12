package io.github.vadimbabich.workspace.web.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

/**
 * One invalid part of a request, as an entry of a problem's {@code errors} member. It names a body member by a JSON
 * pointer (RFC 6901, plain form, as a fragment is not valid for application/json) or a query parameter by its name.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InvalidInput(String detail, @Nullable String pointer, @Nullable String parameter) {

  private static final String UNDECLARED_PARAMETER = "The operation documents no such query parameter.";

  public static InvalidInput undeclaredParameter(String parameterName) {
    return new InvalidInput(UNDECLARED_PARAMETER, null, parameterName);
  }
}

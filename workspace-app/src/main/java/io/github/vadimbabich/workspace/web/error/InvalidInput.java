package io.github.vadimbabich.workspace.web.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/**
 * One entry of a problem's {@code errors} member. The pointer is a plain JSON pointer (RFC 6901), because its
 * fragment form is not valid for application/json.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InvalidInput(String detail, @Nullable String pointer, @Nullable String parameter) {

  private static final String UNKNOWN_MEMBER = "The request body's schema has no such member.";
  private static final String MISSING_ITEM = "No item the caller may see has this id.";
  private static final String UNDECLARED_PARAMETER = "The operation documents no such query parameter.";
  private static final String REPEATED_ATTRIBUTES = "An earlier entry of the list is for the same attributes.";

  public static InvalidInput unknownMember(UnrecognizedPropertyException unknownMember) {
    return new InvalidInput(UNKNOWN_MEMBER, pointerTo(unknownMember.getPath()), null);
  }

  public static InvalidInput missingItemAt(String pointer) {
    return new InvalidInput(MISSING_ITEM, pointer, null);
  }

  public static InvalidInput repeatedAttributesAt(String pointer) {
    return new InvalidInput(REPEATED_ATTRIBUTES, pointer, null);
  }

  public static InvalidInput undeclaredParameter(String parameterName) {
    return new InvalidInput(UNDECLARED_PARAMETER, null, parameterName);
  }

  private static String pointerTo(List<JacksonException.Reference> pathFromTheRoot) {
    StringBuilder pointer = new StringBuilder();

    for (JacksonException.Reference step : pathFromTheRoot) {
      pointer.append('/').append(tokenOf(step));
    }

    return pointer.toString();
  }

  private static String tokenOf(JacksonException.Reference step) {
    String memberName = step.getPropertyName();

    if (memberName == null) {
      return String.valueOf(step.getIndex());
    }

    return memberName
        .replace("~", "~0")
        .replace("/", "~1");
  }
}

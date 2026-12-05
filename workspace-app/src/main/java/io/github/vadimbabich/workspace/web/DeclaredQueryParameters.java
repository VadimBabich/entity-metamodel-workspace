package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.WorkspaceApplication;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.server.ServerWebExchange;

// The framework drops a query parameter no handler argument names, so a misspelt filter would read as no filter.
// Scoped to this application: unscoped, the advice also refuses the actuator's own parameters.
@ControllerAdvice(basePackageClasses = WorkspaceApplication.class)
class DeclaredQueryParameters {

  private static final String REFUSED_PARAMETER = "parameter";

  private final Map<HandlerMethod, Set<String>> declaredNamesByOperation = new ConcurrentHashMap<>();

  @ModelAttribute
  void refuseParametersTheOperationDoesNotDeclare(ServerWebExchange exchange) {
    Object matchedHandler = exchange.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);

    if (!(matchedHandler instanceof HandlerMethod operation)) {
      return;
    }

    Set<String> declaredNames = declaredNamesOf(operation);

    for (String sentName : exchange.getRequest().getQueryParams().keySet()) {
      if (!declaredNames.contains(sentName)) {
        throw refusalNaming(sentName);
      }
    }
  }

  private Set<String> declaredNamesOf(HandlerMethod operation) {
    return declaredNamesByOperation.computeIfAbsent(operation, DeclaredQueryParameters::requestParamNamesOf);
  }

  private static Set<String> requestParamNamesOf(HandlerMethod operation) {
    Set<String> declaredNames = new HashSet<>();

    for (MethodParameter argument : operation.getMethodParameters()) {
      RequestParam queryParameter = argument.getParameterAnnotation(RequestParam.class);

      if (queryParameter != null) {
        declaredNames.add(queryParameter.name());
      }
    }

    return Set.copyOf(declaredNames);
  }

  private static ProblemConditionException refusalNaming(String undeclaredName) {
    ProblemConditionException refusal = new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    refusal.getBody().setProperty(REFUSED_PARAMETER, undeclaredName);

    return refusal;
  }
}

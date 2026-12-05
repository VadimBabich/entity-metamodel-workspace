package io.github.vadimbabich.workspace.web;

import io.github.vadimbabich.workspace.contract.model.ListingSortKey;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.reactive.config.WebFluxConfigurer;

// The generated interface binds the sort keys as an enum; without a converter only the Java constant names bind,
// not the wire values the contract documents. An unknown key's refusal reaches the client as unsupported-sort only
// because ApiExceptionHandler unwraps it from the binding failure the framework wraps it in.
@Configuration(proxyBeanMethods = false)
class ListingSortKeyBinding implements WebFluxConfigurer {

  @Override
  public void addFormatters(FormatterRegistry registry) {
    registry.addConverter(String.class, ListingSortKey.class, ListingSortKeyBinding::sortKeyOf);
  }

  private static ListingSortKey sortKeyOf(String wireValue) {
    try {
      return ListingSortKey.fromValue(wireValue);
    } catch (IllegalArgumentException _) {
      throw new ProblemConditionException(ProblemCondition.UNSUPPORTED_SORT);
    }
  }
}

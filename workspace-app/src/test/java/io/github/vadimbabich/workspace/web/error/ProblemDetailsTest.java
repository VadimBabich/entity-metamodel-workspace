package io.github.vadimbabich.workspace.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Tracer;
import java.net.URI;
import java.util.Locale;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

class ProblemDetailsTest {

  private static final String REQUEST_PATH = "/api/v1/top-level-folders";
  private static final URI LIBRARY_TYPE = URI.create("https://library.example/problems/quota-exceeded");

  private final ResourceBundleMessageSource messages = applicationMessages();
  private final ProblemDetails problems = new ProblemDetails(messages, Tracer.NOOP);

  @Test
  void aFrameworkProblemWithATypeOfItsOwnKeepsItsWordingAndGainsOnlyTheOccurrence() {
    ProblemDetail libraryProblem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Quota exceeded.");
    libraryProblem.setType(LIBRARY_TYPE);
    libraryProblem.setTitle("Quota");
    ServerWebExchange exchange = requestExchange();

    ProblemDetail completedProblem = problems.completed(libraryProblem, exchange);

    assertThat(completedProblem.getType()).isEqualTo(LIBRARY_TYPE);
    assertThat(completedProblem.getTitle()).isEqualTo("Quota");
    assertThat(completedProblem.getDetail()).isEqualTo("Quota exceeded.");
    assertThat(completedProblem.getInstance()).isEqualTo(URI.create(REQUEST_PATH));
    assertThat(completedProblem.getProperties()).containsEntry("requestId", exchange.getRequest().getId());
  }

  @Test
  void aProblemWithoutATraceCarriesNoTraceId() {
    ProblemDetail problem = problems.of(ProblemCondition.ITEM_NOT_FOUND, requestExchange());

    assertThat(problem.getProperties()).doesNotContainKey("traceId");
  }

  @ParameterizedTest(name = "type {0}")
  @MethodSource("typesThatAreNotTheFrameworksOwn")
  void aFrameworkBadRequestWithoutATypeOfItsOwnIsDescribedAsAnInvalidRequest(String label, @Nullable URI type) {
    ProblemDetail frameworkProblem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Type mismatch.");
    frameworkProblem.setType(type);

    ProblemDetail completedProblem = problems.completed(frameworkProblem, requestExchange());

    assertThat(completedProblem.getType()).isEqualTo(ProblemCondition.INVALID_REQUEST.type());
    assertThat(completedProblem.getDetail()).isEqualTo(invalidRequestDetail());
  }

  static Stream<Arguments> typesThatAreNotTheFrameworksOwn() {
    return Stream.of(
        Arguments.of("unset", null),
        Arguments.of("about:blank", URI.create("about:blank")));
  }

  @Test
  void aFrameworkProblemWithoutATypeLosesTheWordingItCameWith() {
    ProblemDetail frameworkProblem =
        ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No handler in com.example.internal.Router");
    frameworkProblem.setTitle("Internal routing table miss");

    ProblemDetail completedProblem = problems.completed(frameworkProblem, requestExchange());

    assertThat(completedProblem.getTitle()).isEqualTo(HttpStatus.NOT_FOUND.getReasonPhrase());
    assertThat(completedProblem.getDetail()).isEqualTo(notFoundDetail());
  }

  private String invalidRequestDetail() {
    return messages.getMessage("problem.invalid-request.detail", null, Locale.ROOT);
  }

  private String notFoundDetail() {
    return messages.getMessage("problem.status.404.detail", null, Locale.ROOT);
  }

  private static ServerWebExchange requestExchange() {
    return MockServerWebExchange.from(MockServerHttpRequest.get(REQUEST_PATH));
  }

  private static ResourceBundleMessageSource applicationMessages() {
    ResourceBundleMessageSource applicationMessages = new ResourceBundleMessageSource();
    applicationMessages.setBasename("messages");
    applicationMessages.setFallbackToSystemLocale(false);

    return applicationMessages;
  }
}

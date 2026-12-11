package io.github.vadimbabich.workspace.support;

import io.github.vadimbabich.entitymetamodel.runtime.NonUniqueRowException;
import io.github.vadimbabich.workspace.identity.Caller;
import java.security.Principal;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@TestConfiguration(proxyBeanMethods = false)
public class FailingEndpoints {

  public static final String UNEXPECTED_FAILURE = "/test/failures/unexpected";
  public static final String FAILURE_THREE_OPERATORS_DEEP = "/test/failures/three-operators-deep";
  public static final String LIBRARY_ARGUMENT_FAILURE = "/test/failures/library-argument";
  public static final String NON_UNIQUE_ROW = "/test/failures/non-unique-row";
  public static final String INTERNAL_DETAIL = "internal-detail-that-must-not-leave-the-server";
  public static final String DEEPLY_WRAPPED_FAILURE = "/test/failures/deeply-wrapped";
  public static final String ROOT_CAUSE_DETAIL = "root-cause-detail";
  public static final String LONG_MESSAGE_FAILURE = "/test/failures/long-message";
  public static final String LONG_ROOT_CAUSE_MESSAGE_FAILURE = "/test/failures/long-root-cause-message";
  public static final String LONG_CJK_MESSAGE_FAILURE = "/test/failures/long-cjk-message";
  public static final String LONG_CONTROL_CHARACTER_MESSAGE_FAILURE = "/test/failures/long-control-character-message";
  public static final int LONG_MESSAGE_LENGTH = 20_000;
  public static final String FILTER_FAILURE = "/test/failures/in-filter";
  public static final String FILTER_UNAVAILABLE = "/test/failures/in-filter-unavailable";
  public static final String RETRY_AFTER_SECONDS = "10";
  public static final String CURRENT_CALLER = "/test/caller";
  public static final String CURRENT_AUTHENTICATION = "/test/authentication";

  @Bean
  WebFilter failingFilter() {
    return FailingEndpoints::failOnFilterPaths;
  }

  private static Mono<Void> failOnFilterPaths(ServerWebExchange exchange, WebFilterChain chain) {
    String path = exchange.getRequest().getPath().value();

    if (path.equals(FILTER_FAILURE)) {
      return Mono.error(new IllegalStateException(INTERNAL_DETAIL));
    }

    if (path.equals(FILTER_UNAVAILABLE)) {
      ErrorResponseException unavailable = new ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE);
      unavailable.getHeaders().set(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);

      return Mono.error(unavailable);
    }

    return chain.filter(exchange);
  }

  @RestController
  static class Failures {

    @GetMapping(UNEXPECTED_FAILURE)
    Mono<String> unexpected() {
      return Mono.error(new IllegalStateException(INTERNAL_DETAIL));
    }

    @GetMapping(FAILURE_THREE_OPERATORS_DEEP)
    Mono<String> threeOperatorsDeep() {
      return Mono.just(1)
          .map(Failures::increment)
          .flatMap(Failures::failOn)
          .map(String::valueOf);
    }

    @GetMapping(CURRENT_CALLER)
    Mono<Caller> currentCaller() {
      return Caller.current();
    }

    @GetMapping(CURRENT_AUTHENTICATION)
    Mono<Map<String, Object>> currentAuthentication(ServerWebExchange exchange) {
      Mono<Object> securityContextPrincipal = ReactiveSecurityContextHolder.getContext()
          .mapNotNull(SecurityContext::getAuthentication)
          .mapNotNull(Authentication::getPrincipal);

      return securityContextPrincipal.zipWith(exchange.getPrincipal(), Failures::describe);
    }

    private static Map<String, Object> describe(Object securityContextPrincipal, Principal exchangePrincipal) {
      return Map.of("principal", securityContextPrincipal, "exchangePrincipalName", exchangePrincipal.getName());
    }

    @GetMapping(DEEPLY_WRAPPED_FAILURE)
    Mono<String> deeplyWrapped() {
      IllegalArgumentException rootCause = rootCauseFramesDeep(400);

      return Mono.error(new IllegalStateException(INTERNAL_DETAIL, rootCause));
    }

    @GetMapping(LONG_MESSAGE_FAILURE)
    Mono<String> longMessage() {
      return Mono.error(new IllegalStateException(longEscapedMessage(), rootCauseFramesDeep(400)));
    }

    @GetMapping(LONG_ROOT_CAUSE_MESSAGE_FAILURE)
    Mono<String> longRootCauseMessage() {
      return Mono.error(new IllegalStateException(longEscapedMessage()));
    }

    @GetMapping(LONG_CJK_MESSAGE_FAILURE)
    Mono<String> longCjkMessage() {
      return Mono.error(new IllegalStateException("文".repeat(LONG_MESSAGE_LENGTH)));
    }

    @GetMapping(LONG_CONTROL_CHARACTER_MESSAGE_FAILURE)
    Mono<String> longControlCharacterMessage() {
      return Mono.error(new IllegalStateException(String.valueOf((char) 1).repeat(LONG_MESSAGE_LENGTH)));
    }

    private static String longEscapedMessage() {
      return "\t\"é".repeat(LONG_MESSAGE_LENGTH / 3);
    }

    @GetMapping(NON_UNIQUE_ROW)
    Mono<String> nonUniqueRow() {
      return Mono.error(new NonUniqueRowException(INTERNAL_DETAIL));
    }

    @GetMapping(LIBRARY_ARGUMENT_FAILURE)
    Mono<String> libraryArgument() {
      return Mono.error(new IllegalArgumentException(INTERNAL_DETAIL));
    }

    private static IllegalArgumentException rootCauseFramesDeep(int remainingFrames) {
      if (remainingFrames == 0) {
        return new IllegalArgumentException(ROOT_CAUSE_DETAIL);
      }

      return rootCauseFramesDeep(remainingFrames - 1);
    }

    private static int increment(int count) {
      return count + 1;
    }

    private static Mono<Integer> failOn(int count) {
      return Mono.error(new IllegalStateException(INTERNAL_DETAIL + " " + count));
    }
  }
}

package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.FailingEndpoints.DEEPLY_WRAPPED_FAILURE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.FILTER_UNAVAILABLE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.INTERNAL_DETAIL;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.LONG_MESSAGE_FAILURE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.LONG_CJK_MESSAGE_FAILURE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.LONG_CONTROL_CHARACTER_MESSAGE_FAILURE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.LONG_ROOT_CAUSE_MESSAGE_FAILURE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.ROOT_CAUSE_DETAIL;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.UNEXPECTED_FAILURE;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestTokens.signedTokenWithEmail;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.github.vadimbabich.workspace.support.ClientTrace;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.HttpHandler;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.transaction.CannotCreateTransactionException;
import reactor.core.publisher.Flux;
import reactor.netty.channel.AbortedException;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@WorkspaceIntegrationTest
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Log lines: one JSON object each, a constant message, every variable a member")
class LogLinesIT {

  private static final String NODE_QUERIES = "io.github.vadimbabich.workspace.folders.NodeQueriesImpl";
  private static final String APPLICATION_LOGGERS = "io.github.vadimbabich.workspace";
  private static final String PROBE_EMAIL = "log-probe@example.org";
  private static final String PROBE_SEARCH_TEXT = "private-search-text";
  private static final String FORGED_LINE = "{\"message\":\"a forged line\"}";
  private static final String STACK_TRACE_MAX_LENGTH = "logging.structured.json.stacktrace.max-length";
  private static final int DOCKER_LINE_LIMIT_BYTES = 16 * 1024;
  private static final int ERROR_MESSAGE_MAX_LENGTH = 1_000;
  private static final String TRACE_ID = "[0-9a-f]{32}";
  private static final String SPAN_ID = "[0-9a-f]{16}";
  private static final String OLDER_CLIENT_TRACE_ID = "463ac35c9f6413ad";
  private static final String OLDER_CLIENT_B3 = OLDER_CLIENT_TRACE_ID + "-0020000000000001-1";
  private static final ParameterizedTypeReference<Map<String, Object>> PROBLEM = new ParameterizedTypeReference<>() {
  };

  @Autowired
  WebTestClient client;

  @Autowired
  HttpHandler application;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  JsonMapper jsonMapper;

  @Autowired
  Environment environment;

  @Test
  @DisplayName("a query line names its query and carries its variables and its multi-line preview as members")
  void aQueryLineCarriesItsVariablesAsMembers(CapturedOutput output) {
    long projects = fixtures.seedAcmeWithFolder("Projects");

    atDebug(NODE_QUERIES, () -> client.mutateWith(alice()).get().uri(childrenPath(projects) + "?limit=7").exchange()
        .expectStatus().isOk());

    JsonNode pageLine = onlyLineWhere(output, "queryName", "firstPageIn");

    assertThat(pageLine.path("message").asString()).isEqualTo("query");
    assertThat(pageLine.path("scope").asString()).contains(String.valueOf(projects));
    assertThat(pageLine.path("limit").isNumber()).isTrue();
    assertThat(pageLine.path("sqlPreview").asString()).startsWith("SELECT ").contains("\n");
  }

  @Test
  @DisplayName("an existence check logs its folder under the key every folder query uses, with the same type")
  void anExistenceCheckLogsItsFolderUnderTheSharedKey(CapturedOutput output) {
    long projects = fixtures.seedAcmeWithFolder("Projects");

    atDebug(NODE_QUERIES, () -> client.mutateWith(alice()).get().uri(childrenPath(projects)).exchange()
        .expectStatus().isOk());

    JsonNode existenceCheck = onlyLineWhere(output, "queryName", "isListableFolder");

    assertThat(existenceCheck.path("folderId").isNumber()).as("folderId %s", existenceCheck.path("folderId")).isTrue();
    assertThat(existenceCheck.path("folderId").asLong()).isEqualTo(projects);
    assertThat(existenceCheck.has("subject")).isFalse();
  }

  @Test
  @DisplayName("a server error writes one ERROR line with the request, the status and the error's code as members")
  void aServerErrorLineCarriesTheRequestTheStatusAndTheCode(CapturedOutput output) {
    Map<String, Object> problem = problemAt(FILTER_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);
    String requestId = String.valueOf(problem.get("requestId"));

    JsonNode errorLine = onlyServerErrorLineIn(output, problem);
    JsonNode error = errorLine.path("error");

    assertThat(errorLine.path("log").path("level").asString()).isEqualTo("ERROR");
    assertThat(errorLine.path("http").path("request").path("id").asString()).isEqualTo(requestId);
    assertThat(errorLine.path("http").path("response").path("status_code").asInt()).isEqualTo(503);
    assertThat(errorLine.path("message").asString()).doesNotContain(requestId).doesNotContain("503");
    assertThat(error.path("code").asString()).isEqualTo("service-unavailable");
    assertThat(error.path("type").asString()).isEqualTo("org.springframework.web.ErrorResponseException");
    assertThat(error.path("stack_trace").asString()).startsWith("org.springframework.web.ErrorResponseException");
  }

  @Test
  @DisplayName("a server error's stack trace starts at the root cause and stays within the configured length")
  void aServerErrorStackTraceStartsAtTheRootCauseWithinItsLength(CapturedOutput output) {
    Map<String, Object> problem = problemAt(DEEPLY_WRAPPED_FAILURE, HttpStatus.INTERNAL_SERVER_ERROR);

    JsonNode error = onlyServerErrorLineIn(output, problem).path("error");
    String stackTrace = error.path("stack_trace").asString();
    int maxLength = environment.getRequiredProperty(STACK_TRACE_MAX_LENGTH, Integer.class);

    assertThat(error.path("type").asString()).isEqualTo("java.lang.IllegalStateException");
    assertThat(error.path("message").asString()).isEqualTo(INTERNAL_DETAIL);
    assertThat(error.path("code").asString()).isEqualTo("internal-server-error");
    assertThat(stackTrace)
        .startsWith("java.lang.IllegalArgumentException: " + ROOT_CAUSE_DETAIL)
        .hasSizeLessThanOrEqualTo(maxLength);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      LONG_MESSAGE_FAILURE,
      LONG_ROOT_CAUSE_MESSAGE_FAILURE,
      LONG_CJK_MESSAGE_FAILURE,
      LONG_CONTROL_CHARACTER_MESSAGE_FAILURE})
  @DisplayName("a server error with a long, escaped message stays one line below Docker's 16 KiB limit")
  void aServerErrorWithALongMessageStaysBelowDockersLineLimit(String failurePath, CapturedOutput output) {
    problemAt(failurePath, HttpStatus.INTERNAL_SERVER_ERROR);

    String renderedLine = onlyRenderedErrorLineIn(output);
    JsonNode error = jsonMapper.readTree(renderedLine).path("error");

    assertThat(renderedLine.getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(DOCKER_LINE_LIMIT_BYTES);
    assertThat(error.path("message").asString()).hasSizeLessThanOrEqualTo(ERROR_MESSAGE_MAX_LENGTH);
  }

  @Test
  @DisplayName("a library's error line with a cause also starts at the root cause and stays within the length")
  void aLibraryErrorLineWithACauseFollowsTheSameStackTraceSettings(CapturedOutput output) {
    IllegalArgumentException rootCause = new IllegalArgumentException(ROOT_CAUSE_DETAIL);

    LoggerFactory.getLogger("org.example.library").atError()
        .setCause(new IllegalStateException(INTERNAL_DETAIL, rootCause))
        .log("library failure");

    JsonNode failureLine = onlyLineWhere(output, "message", "library failure");
    String stackTrace = failureLine.path("error").path("stack_trace").asString();
    int maxLength = environment.getRequiredProperty(STACK_TRACE_MAX_LENGTH, Integer.class);

    assertThat(stackTrace)
        .startsWith("java.lang.IllegalArgumentException: " + ROOT_CAUSE_DETAIL)
        .hasSizeLessThanOrEqualTo(maxLength);
  }

  @Test
  @DisplayName("a client error writes no stack trace")
  void aClientErrorWritesNoStackTrace(CapturedOutput output) {
    long projects = fixtures.seedAcmeWithFolder("Projects");

    client.mutateWith(alice()).get().uri(childrenPath(projects) + "?limit=-5").exchange()
        .expectStatus().isBadRequest();

    assertThat(output.getOut()).doesNotContain("stack_trace");
  }

  @ParameterizedTest
  @MethodSource("lostClientConnections")
  @DisplayName("a client that goes away while it sends a body writes no server error")
  void aClientThatGoesAwayWritesNoServerError(Exception lostConnection, CapturedOutput output) {
    sendBodyFailingWith(lostConnection);

    assertThat(output.getOut()).doesNotContain("stack_trace");
  }

  static Stream<Exception> lostClientConnections() {
    return Stream.of(
        new AbortedException("Connection has been closed"),
        new IOException("Connection reset by peer"));
  }

  @Test
  @DisplayName("a database connection that is reset stays a server error, though its cause reads like a lost client")
  void aResetDatabaseConnectionStaysAServerError(CapturedOutput output) {
    IOException reset = new IOException("Connection reset by peer");

    MockServerHttpResponse response = sendBodyFailingWith(
        new CannotCreateTransactionException("Could not open a transaction", reset));

    JsonNode error = jsonMapper.readTree(onlyRenderedErrorLineIn(output)).path("error");

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(error.path("type").asString()).isEqualTo(CannotCreateTransactionException.class.getName());
  }

  @Test
  @DisplayName("an unexpected failure's error line carries the request id as a member, not in its message")
  void anUnexpectedFailureLineCarriesTheRequestIdAsAMember(CapturedOutput output) {
    Map<String, Object> problem = problemAt(UNEXPECTED_FAILURE, HttpStatus.INTERNAL_SERVER_ERROR);
    String requestId = String.valueOf(problem.get("requestId"));

    JsonNode errorLine = onlyServerErrorLineIn(output, problem);

    assertThat(errorLine.path("log").path("level").asString()).isEqualTo("ERROR");
    assertThat(errorLine.path("http").path("request").path("id").asString()).isEqualTo(requestId);
    assertThat(errorLine.path("message").asString()).doesNotContain(requestId);
  }

  @Test
  @DisplayName("a line written on a Reactor thread while a request is served carries the request's trace and span ids")
  void aReactorThreadLineCarriesTheTraceAndSpanIds(CapturedOutput output) {
    long projects = fixtures.seedAcmeWithFolder("Projects");

    atDebug(NODE_QUERIES, () -> client.mutateWith(alice()).get().uri(childrenPath(projects)).exchange()
        .expectStatus().isOk());

    JsonNode pageLine = onlyLineWhere(output, "queryName", "firstPageIn");

    assertThat(pageLine.path("process").path("thread").path("name").asString()).startsWith("reactor-");
    assertThat(pageLine.path("trace").path("id").asString()).matches(TRACE_ID);
    assertThat(pageLine.path("span").path("id").asString()).matches(SPAN_ID);
    assertThat(pageLine.has("traceId")).isFalse();
    assertThat(pageLine.has("spanId")).isFalse();
  }

  @Test
  @DisplayName("a request with a traceparent header continues that trace in its lines and in its problem body")
  void aTraceparentHeaderIsContinuedInTheLinesAndTheProblemBody(CapturedOutput output) {
    fixtures.seedAcme();

    Map<String, Object> problem = client.mutateWith(TestCallers.acmeMember()).get().uri(FILTER_UNAVAILABLE)
        .header("traceparent", ClientTrace.TRACEPARENT)
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        .expectBody(PROBLEM)
        .returnResult()
        .getResponseBody();

    JsonNode warning = onlyServerErrorLineIn(output, Objects.requireNonNull(problem));

    assertThat(problem).containsEntry("traceId", ClientTrace.TRACE_ID);
    assertThat(warning.path("trace").path("id").asString()).isEqualTo(ClientTrace.TRACE_ID);
  }

  @Test
  @DisplayName("an older client's b3 header is continued too, with its 16-character trace id")
  void anOlderClientsB3HeaderIsContinued() {
    fixtures.seedAcme();

    Map<String, Object> problem = client.mutateWith(TestCallers.acmeMember()).get().uri(FILTER_UNAVAILABLE)
        .header("b3", OLDER_CLIENT_B3)
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        .expectBody(PROBLEM)
        .returnResult()
        .getResponseBody();

    assertThat(problem).containsEntry("traceId", OLDER_CLIENT_TRACE_ID);
  }

  @Test
  @DisplayName("an error response carries the trace id its error line carries")
  void anErrorResponseCarriesTheTraceIdOfItsErrorLine(CapturedOutput output) {
    Map<String, Object> problem = problemAt(UNEXPECTED_FAILURE, HttpStatus.INTERNAL_SERVER_ERROR);

    JsonNode errorLine = onlyServerErrorLineIn(output, problem);

    assertThat(String.valueOf(problem.get("traceId"))).matches(TRACE_ID);
    assertThat(errorLine.path("trace").path("id").asString()).isEqualTo(problem.get("traceId"));
  }

  @Test
  @DisplayName("every line names the service: its name, the build's version, the environment and the node")
  void everyLineNamesTheService(CapturedOutput output) {
    Map<String, Object> problem = problemAt(FILTER_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);

    JsonNode service = onlyServerErrorLineIn(output, problem).path("service");

    assertThat(service.path("name").asString()).isEqualTo("workspace");
    assertThat(service.path("version").asString()).matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?");
    assertThat(service.path("environment").asString()).isEqualTo("integration-test");
    assertThat(service.path("node").path("name").asString()).isNotBlank();
  }

  @Test
  @DisplayName("with every application logger at DEBUG, no line carries the token, the user's email or the query string")
  void noLineCarriesTheTokenTheEmailOrTheQueryString(CapturedOutput output) {
    fixtures.seedAcme();
    String token = signedTokenWithEmail("log-probe-subject", PROBE_EMAIL);

    atDebug(APPLICATION_LOGGERS, () -> client.get().uri("/api/v1/top-level-folders?q=" + PROBE_SEARCH_TEXT)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .exchange()
        .expectStatus().isOk());

    assertThat(output.getAll()).contains("sqlPreview").doesNotContain(token, "Bearer", PROBE_EMAIL, PROBE_SEARCH_TEXT);
  }

  @Test
  @DisplayName("a line break in a message or a value stays inside one JSON line and forges none")
  void aLineBreakStaysInsideOneJsonLine(CapturedOutput output) {
    LoggerFactory.getLogger(LogLinesIT.class).atWarn()
        .addKeyValue("forgingValue", "value\r\n" + FORGED_LINE)
        .log("message\r\n" + FORGED_LINE);

    JsonNode forgingLine = onlyLineWhere(output, "forgingValue", "value\r\n" + FORGED_LINE);

    assertThat(forgingLine.path("message").asString()).isEqualTo("message\r\n" + FORGED_LINE);
    assertThat(output.getAll().lines()).noneMatch(physicalLine -> physicalLine.startsWith(FORGED_LINE));
  }

  private MockServerHttpResponse sendBodyFailingWith(Exception failure) {
    fixtures.seedAcme();

    MockServerHttpRequest request = MockServerHttpRequest.post("/api/v1/top-level-folders")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + signedTokenWithEmail(ALICE, PROBE_EMAIL))
        .contentType(MediaType.APPLICATION_JSON)
        .body(Flux.error(failure));
    MockServerHttpResponse response = new MockServerHttpResponse();

    StepVerifier.create(application.handle(request, response)).verifyComplete();

    return response;
  }

  private static void atDebug(String loggerName, Runnable request) {
    Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
    Level previousLevel = logger.getLevel();

    logger.setLevel(Level.DEBUG);
    try {
      request.run();
    } finally {
      logger.setLevel(previousLevel);
    }
  }

  private Map<String, Object> problemAt(String path, HttpStatus expectedStatus) {
    fixtures.seedAcme();

    Map<String, Object> problem = client.mutateWith(TestCallers.acmeMember()).get().uri(path).exchange()
        .expectStatus().isEqualTo(expectedStatus)
        .expectBody(PROBLEM)
        .returnResult()
        .getResponseBody();

    return Objects.requireNonNull(problem);
  }

  private JsonNode onlyLineWhere(CapturedOutput output, String member, String expectedValue) {
    List<JsonNode> matchingLines = new ArrayList<>();

    for (JsonNode line : jsonLinesOf(output)) {
      if (expectedValue.equals(line.path(member).asString(""))) {
        matchingLines.add(line);
      }
    }

    assertThat(matchingLines).as("lines whose %s is %s", member, expectedValue).hasSize(1);

    return matchingLines.getFirst();
  }

  private JsonNode onlyServerErrorLineIn(CapturedOutput output, Map<String, Object> problem) {
    String requestTraceId = String.valueOf(problem.get("traceId"));
    List<JsonNode> serverErrorLines = new ArrayList<>();

    for (JsonNode line : jsonLinesOf(output)) {
      String traceId = line.path("trace").path("id").asString("");
      String level = line.path("log").path("level").asString("");

      if (traceId.equals(requestTraceId) && List.of("WARN", "ERROR").contains(level)) {
        serverErrorLines.add(line);
      }
    }

    assertThat(serverErrorLines).as("warnings and errors of the request's trace, from any logger").hasSize(1);

    return serverErrorLines.getFirst();
  }

  private static String onlyRenderedErrorLineIn(CapturedOutput output) {
    List<String> matchingLines = new ArrayList<>();

    for (String physicalLine : output.getOut().lines().toList()) {
      if (physicalLine.startsWith("{") && physicalLine.contains("\"error\":")) {
        matchingLines.add(physicalLine);
      }
    }

    assertThat(matchingLines).as("rendered lines with an error member").hasSize(1);

    return matchingLines.getFirst();
  }

  private List<JsonNode> jsonLinesOf(CapturedOutput output) {
    List<JsonNode> jsonLines = new ArrayList<>();

    for (String physicalLine : output.getOut().lines().toList()) {
      if (physicalLine.startsWith("{")) {
        jsonLines.add(jsonMapper.readTree(physicalLine));
      }
    }

    assertThat(jsonLines).as("JSON lines in the captured output").isNotEmpty();

    return jsonLines;
  }
}

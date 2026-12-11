package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.FailingEndpoints.FILTER_UNAVAILABLE;
import static io.github.vadimbabich.workspace.support.FailingEndpoints.UNEXPECTED_FAILURE;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestTokens.signedTokenWithEmail;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;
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
  private static final String PROBLEM_HANDLER = "io.github.vadimbabich.workspace.web.error.ProblemWebExceptionHandler";
  private static final String TRACE_ID = "[0-9a-f]{32}";
  private static final String SPAN_ID = "[0-9a-f]{16}";
  private static final String CLIENT_TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
  private static final String CLIENT_TRACEPARENT = "00-" + CLIENT_TRACE_ID + "-b7ad6b7169203331-01";
  private static final String OLDER_CLIENT_TRACE_ID = "463ac35c9f6413ad";
  private static final String OLDER_CLIENT_B3 = OLDER_CLIENT_TRACE_ID + "-0020000000000001-1";
  private static final ParameterizedTypeReference<Map<String, Object>> PROBLEM = new ParameterizedTypeReference<>() {
  };

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  JsonMapper jsonMapper;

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
  @DisplayName("a server error response's warning carries the request id and the status as nested ECS members")
  void aServerErrorWarningCarriesTheRequestAndTheStatusAsMembers(CapturedOutput output) {
    Map<String, Object> problem = problemAt(FILTER_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);
    String requestId = String.valueOf(problem.get("requestId"));

    JsonNode warning = onlyProblemHandlerLineIn(output);

    assertThat(warning.path("log").path("level").asString()).isEqualTo("WARN");
    assertThat(warning.path("http").path("request").path("id").asString()).isEqualTo(requestId);
    assertThat(warning.path("http").path("response").path("status_code").asInt()).isEqualTo(503);
    assertThat(warning.path("message").asString()).doesNotContain(requestId).doesNotContain("503");
  }

  @Test
  @DisplayName("an unexpected failure's error line carries the request id as a member, not in its message")
  void anUnexpectedFailureLineCarriesTheRequestIdAsAMember(CapturedOutput output) {
    Map<String, Object> problem = problemAt(UNEXPECTED_FAILURE, HttpStatus.INTERNAL_SERVER_ERROR);
    String requestId = String.valueOf(problem.get("requestId"));

    JsonNode errorLine = onlyProblemHandlerLineIn(output);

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
        .header("traceparent", CLIENT_TRACEPARENT)
        .exchange()
        .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        .expectBody(PROBLEM)
        .returnResult()
        .getResponseBody();

    JsonNode warning = onlyProblemHandlerLineIn(output);

    assertThat(problem).containsEntry("traceId", CLIENT_TRACE_ID);
    assertThat(warning.path("trace").path("id").asString()).isEqualTo(CLIENT_TRACE_ID);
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

    JsonNode errorLine = onlyProblemHandlerLineIn(output);

    assertThat(String.valueOf(problem.get("traceId"))).matches(TRACE_ID);
    assertThat(errorLine.path("trace").path("id").asString()).isEqualTo(problem.get("traceId"));
  }

  @Test
  @DisplayName("every line names the service: its name, the build's version, the environment and the node")
  void everyLineNamesTheService(CapturedOutput output) {
    problemAt(FILTER_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE);

    JsonNode service = onlyProblemHandlerLineIn(output).path("service");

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

  private JsonNode onlyProblemHandlerLineIn(CapturedOutput output) {
    List<JsonNode> handlerLines = new ArrayList<>();

    for (JsonNode line : jsonLinesOf(output)) {
      if (PROBLEM_HANDLER.equals(line.path("log").path("logger").asString(""))) {
        handlerLines.add(line);
      }
    }

    assertThat(handlerLines).as("lines of the problem handler").hasSize(1);

    return handlerLines.getFirst();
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

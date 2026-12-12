package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.ContractDocument;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.TestCallers;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("API documentation: the authored document and Swagger UI open without a token, nothing else")
class ApiDocumentationIT {

  private static final String DOCUMENT_PATH = "/openapi/workspace.yaml";
  private static final String UI_PATH = "/docs/index.html";
  private static final Pattern LINKED_ASSET = Pattern.compile("(?:href|src)=\"([^\"]+)\"");

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Test
  @DisplayName("the document served is the authored workspace.yaml, byte for byte")
  void theServedDocumentIsTheAuthoredOne() throws IOException {
    byte[] servedDocument = client.get().uri(DOCUMENT_PATH).exchange()
        .expectStatus().isOk()
        .expectBody().returnResult().getResponseBody();

    assertThat(servedDocument).isEqualTo(Files.readAllBytes(ContractDocument.AUTHORED_DOCUMENT));
  }

  @Test
  @DisplayName("Swagger UI is served and pointed at the authored document")
  void swaggerUiIsServedAndReadsTheAuthoredDocument() {
    String page = client.get().uri(UI_PATH).exchange()
        .expectStatus().isOk()
        .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_HTML)
        .expectBody(String.class).returnResult().getResponseBody();
    String initializer = client.get().uri("/docs/swagger-initializer.js").exchange()
        .expectStatus().isOk()
        .expectBody(String.class).returnResult().getResponseBody();

    assertThat(page).isNotNull();

    List<String> assetPaths = assetPathsOf(page);

    assertThat(assetPaths).contains("/webjars/swagger-ui/swagger-ui-bundle.js", "/docs/swagger-initializer.js");
    assertThat(initializer).contains("url: \"" + DOCUMENT_PATH + "\"", "validatorUrl: null");

    for (String assetPath : assetPaths) {
      client.get().uri(assetPath).exchange().expectStatus().isOk();
    }
  }

  private static List<String> assetPathsOf(String page) {
    List<String> assetPaths = new ArrayList<>();
    Matcher linkedAsset = LINKED_ASSET.matcher(page);

    while (linkedAsset.find()) {
      assetPaths.add(linkedAsset.group(1));
    }

    return assetPaths;
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "/v3/api-docs", "/v3/api-docs/swagger-config", "/swagger-ui.html", "/swagger-ui/index.html",
      "/api/v1/top-level-folders", "/openapi/other.yaml", "/docs/other.html", "/webjars/other/file.js",
      "/webjars/swagger-ui/index.html", "/webjars/swagger-ui/swagger-initializer.js"})
  @DisplayName("every other path still asks for a token")
  void everyOtherPathStillAsksForAToken(String closedPath) {
    client.get().uri(closedPath).exchange().expectStatus().isUnauthorized();
  }

  @Test
  @DisplayName("no document is generated from the code, even for a caller with a token")
  void noDocumentIsGeneratedFromTheCode() {
    fixtures.seedAcme();

    client.mutateWith(TestCallers.acmeMember()).get().uri("/v3/api-docs").exchange().expectStatus().isNotFound();
  }
}

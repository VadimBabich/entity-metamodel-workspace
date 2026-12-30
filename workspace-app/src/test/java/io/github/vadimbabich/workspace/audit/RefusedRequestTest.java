package io.github.vadimbabich.workspace.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import io.github.vadimbabich.workspace.support.ContractDocument;
import io.github.vadimbabich.workspace.support.ContractDocument.Operation;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

@DisplayName("What a refused request asked for")
class RefusedRequestTest {

  private static final long ITEM = 42;
  private static final String ANOTHER_ID = "77";
  private static final List<String> VARIABLES_OF_AN_ITEM = List.of("{folderId}", "{fileId}", "{itemId}");
  private static final Map<String, String> ACTIONS = Map.ofEntries(
      entry("get", "read"), entry("post", "create"), entry("put", "update"), entry("patch", "update"),
      entry("delete", "delete"));

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("operationsOfTheContract")
  @DisplayName("the item is the one a contract path names, never an operation, a tag or a version")
  void theItemIsTheOneTheContractsPathNames(String method, String path) {
    Optional<Long> namedItem = Optional.empty();

    for (String variable : VARIABLES_OF_AN_ITEM) {
      if (path.contains(variable)) {
        namedItem = Optional.of(ITEM);
        break;
      }
    }

    RefusedRequest expected =
        new RefusedRequest(ACTIONS.get(method), namedItem, path.startsWith("/api/v1/trash/{itemId}"));

    assertThat(refused(method, concrete(path))).isEqualTo(expected);
  }

  static Stream<Arguments> operationsOfTheContract() {
    return ContractDocument.operations().stream()
        .map((Operation operation) -> Arguments.of(operation.method(), operation.path()));
  }

  @ParameterizedTest
  @CsvSource({
      "/api/v1/operations/42, , false",
      "/api/v1/items/42/tags/77, 42, false",
      "/api/v1/files/42/versions/77/content, 42, false",
      "/api/v1/trash/42, 42, true",
      "/api/v1/trash/42/restoration, 42, true"})
  void theItemAndItsStateFollowFromThePath(String path, @Nullable Long itemId, boolean inTrash) {
    assertThat(refused("get", path)).isEqualTo(new RefusedRequest("read", Optional.ofNullable(itemId), inTrash));
  }

  @Test
  void aHeadIsARead() {
    assertThat(refused("head", "/api/v1/items/42").action()).isEqualTo("read");
  }

  @ParameterizedTest
  @ValueSource(strings = {"007", "+42", "abc", "99999999999999999999", "%20"})
  @DisplayName("an id no item can have counts as none")
  void anIdNoItemCanHaveCountsAsNone(String wireId) {
    assertThat(refused("get", "/api/v1/items/" + wireId).itemId()).isEmpty();
  }

  @Test
  @DisplayName("an encoded id is the item the operation would have worked on")
  void anEncodedIdIsDecodedAsTheOperationWouldDecodeIt() {
    assertThat(refused("get", "/api/v1/items/%34%32").itemId()).contains(ITEM);
  }

  @Test
  @DisplayName("an item the body names replaces the one in the path, even when its id names no stored key")
  void anItemTheBodyNamesReplacesTheOneInThePath() {
    RefusedRequest move = refused("patch", "/api/v1/items/42");

    assertThat(move.naming(Optional.of(7L))).isEqualTo(new RefusedRequest("update", Optional.of(7L), false));
    assertThat(move.naming(Optional.empty())).isEqualTo(new RefusedRequest("update", Optional.empty(), false));
  }

  private static RefusedRequest refused(String method, String path) {
    HttpMethod httpMethod = HttpMethod.valueOf(method.toUpperCase(Locale.ROOT));

    return RefusedRequest.of(MockServerHttpRequest.method(httpMethod, URI.create(path)).build());
  }

  private static String concrete(String contractPath) {
    String path = contractPath;

    for (String variable : VARIABLES_OF_AN_ITEM) {
      path = path.replace(variable, String.valueOf(ITEM));
    }

    return path.replaceAll("\\{\\w+}", ANOTHER_ID);
  }
}

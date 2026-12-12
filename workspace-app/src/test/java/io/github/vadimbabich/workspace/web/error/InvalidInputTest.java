package io.github.vadimbabich.workspace.web.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("An invalid part of a request, as one entry of a problem's errors")
class InvalidInputTest {

  private static final JsonMapper STRICT_JSON = JsonMapper.builder()
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .build();

  record Owner(String name) {
  }

  record Folder(String name, List<Owner> owners) {
  }

  @Test
  @DisplayName("an unknown member deep in the body is pointed at through every member and index above it")
  void anUnknownNestedMemberIsPointedAtFromTheRoot() {
    String body = """
        {"name": "Drafts", "owners": [{"name": "alice"}, {"name": "bob", "role/of~it": "x"}]}
        """;

    assertThatThrownBy(() -> STRICT_JSON.readValue(body, Folder.class))
        .isInstanceOfSatisfying(UnrecognizedPropertyException.class, unknownMember -> assertThat(
            InvalidInput.unknownMember(unknownMember).pointer()).isEqualTo("/owners/1/role~1of~0it"));
  }

  @Test
  void anUndeclaredParameterIsNamedAndPointsNowhere() {
    InvalidInput undeclared = InvalidInput.undeclaredParameter("sizeGt");

    assertThat(undeclared.parameter()).isEqualTo("sizeGt");
    assertThat(undeclared.pointer()).isNull();
    assertThat(undeclared.detail()).isNotBlank();
  }
}

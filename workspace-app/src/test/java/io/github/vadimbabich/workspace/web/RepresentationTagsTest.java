package io.github.vadimbabich.workspace.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RepresentationTagsTest {

  private final RepresentationTags tags = new RepresentationTags(JsonMapper.builder().build());

  @Test
  void theSameRepresentationHasTheSameTag() {
    assertThat(tags.strongTagOf(Map.of("name", "report.pdf")))
        .isEqualTo(tags.strongTagOf(Map.of("name", "report.pdf")));
  }

  @Test
  void anyChangeInTheRepresentationChangesTheTag() {
    assertThat(tags.strongTagOf(Map.of("name", "report.pdf")))
        .isNotEqualTo(tags.strongTagOf(Map.of("name", "report.PDF")));
  }

  @Test
  void aTagIsAQuotedStrongValidator() {
    assertThat(tags.strongTagOf(Map.of("name", "report.pdf")))
        .matches("\"[A-Za-z0-9_-]{22}\"");
  }
}

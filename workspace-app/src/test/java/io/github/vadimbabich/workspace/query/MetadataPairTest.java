package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MetadataPairTest {

  @Test
  void theFirstColonEndsTheKeyAndTheValueKeepsEverythingAfterIt() {
    MetadataPair pair = MetadataPair.parsed("source:https://example.org/a,b:c");

    assertThat(pair).isEqualTo(new MetadataPair("source", "https://example.org/a,b:c"));
  }

  @Test
  void anEmptyValueIsAValue() {
    assertThat(MetadataPair.parsed("project:")).isEqualTo(new MetadataPair("project", ""));
  }

  @Test
  void textWithoutAColonIsNotAPair() {
    assertThatThrownBy(() -> MetadataPair.parsed("project")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void pairsWrittenAlikeAreOneAndOrderByTheirText() {
    MetadataPair apollo = MetadataPair.parsed("project:apollo");
    MetadataPair draft = MetadataPair.parsed("status:draft");

    assertThat(apollo)
        .isEqualTo(MetadataPair.parsed("project:apollo"))
        .isLessThan(draft);
  }
}

package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ListingFiltersTest {

  @Test
  void theSameFiltersInAnotherOrderOrRepeatedBindTheSameCursor() {
    ListingFilters imagesThenDocuments = new ListingFilters(
        null, null, null, null, null, null, List.of((short) 3, (short) 2, (short) 3), List.of("b/b", "a/a"), List.of(),
        null, List.of());
    ListingFilters documentsThenImages = new ListingFilters(
        null, null, null, null, null, null, List.of((short) 2, (short) 3), List.of("a/a", "b/b", "a/a"), List.of(),
        null, List.of());

    assertThat(imagesThenDocuments.canonicalForm()).isEqualTo(documentsThenImages.canonicalForm());
  }

  @Test
  void valuesHoldingTheFormsSeparatorsCannotMakeTwoFilterSetsAlike() {
    ListingFilters typeWithBracketedPrefix = new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of("a"), List.of("z];contentTypePrefix=null"), null, List.of());
    ListingFilters bracketedTypeWithPrefix = new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of("a];contentTypePrefix=z"), List.of(), null, List.of());

    assertThat(typeWithBracketedPrefix.canonicalForm()).isNotEqualTo(bracketedTypeWithPrefix.canonicalForm());
  }

  @Test
  void eachFilterChangesTheCanonicalForm() {
    String unfiltered = ListingFilters.NONE.canonicalForm();
    Instant march = Instant.parse("2026-03-01T00:00:00Z");

    List<ListingFilters> eachFilterAlone = List.of(
        new ListingFilters(1L, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, 1L, null, null, null, null, List.of(), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, null, march, null, null, null, List.of(), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, null, null, march, null, null, List.of(), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, null, null, null, march, null, List.of(), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, null, null, null, null, march, List.of(), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, null, null, null, null, null, List.of((short) 3), List.of(), List.of(), null, List.of()),
        new ListingFilters(null, null, null, null, null, null, List.of(), List.of(), List.of(), "report", List.of()),
        new ListingFilters(null, null, null, null, null, null, List.of(), List.of("image/png"), List.of(), null, List.of()),
        new ListingFilters(null, null, null, null, null, null, List.of(), List.of(), List.of("image/"), null, List.of()));

    assertThat(eachFilterAlone)
        .extracting(ListingFilters::canonicalForm)
        .doesNotContain(unfiltered)
        .doesNotHaveDuplicates();
  }
}

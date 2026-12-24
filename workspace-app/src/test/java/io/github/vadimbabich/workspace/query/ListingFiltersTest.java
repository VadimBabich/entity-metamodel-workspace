package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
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

  @Test
  void eachTagFilterChangesTheCanonicalForm() {
    List<ListingFilters> eachTagFilterAlone = List.of(
        ListingFilters.NONE,
        filteredBy(new TagFilter(List.of("Urgent"), List.of(), false)),
        filteredBy(new TagFilter(List.of(), List.of("Urgent"), false)),
        filteredBy(new TagFilter(List.of("Urgent", "Paid"), List.of(), false)),
        filteredBy(new TagFilter(List.of("Urgent"), List.of("Paid"), false)),
        filteredBy(new TagFilter(List.of(), List.of(), true)));

    assertThat(eachTagFilterAlone)
        .extracting(ListingFilters::canonicalForm)
        .doesNotHaveDuplicates();
  }

  @Test
  void theSameTagsInAnotherOrderOrRepeatedBindTheSameCursor() {
    ListingFilters urgentThenPaid = filteredBy(
        new TagFilter(List.of("Urgent", "Paid", "Urgent"), List.of("b", "a"), false));
    ListingFilters paidThenUrgent = filteredBy(
        new TagFilter(List.of("Paid", "Urgent"), List.of("a", "b", "a"), false));

    assertThat(urgentThenPaid.canonicalForm()).isEqualTo(paidThenUrgent.canonicalForm());
  }

  @Test
  @DisplayName("filters without tags keep the canonical form they had before tags, so their cursors stay good")
  void filtersWithoutTagsKeepTheirCanonicalForm() {
    ListingFilters bySize = new ListingFilters(
        1L, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of());

    assertThat(bySize.canonicalForm()).isEqualTo("sizeGte:1#1;");
    assertThat(ListingFilters.NONE.canonicalForm()).isEmpty();
  }

  private static ListingFilters filteredBy(TagFilter tags) {
    return new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of(), false, tags);
  }
}

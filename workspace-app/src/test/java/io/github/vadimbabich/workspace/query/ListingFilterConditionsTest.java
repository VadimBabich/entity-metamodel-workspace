package io.github.vadimbabich.workspace.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.RenderedStatement;
import io.github.vadimbabich.workspace.domain.Node;
import io.github.vadimbabich.workspace.domain.Node__;
import io.github.vadimbabich.workspace.domain.UserMetadata;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.mapping.model.SimpleTypeHolder;
import org.springframework.data.r2dbc.dialect.PostgresDialect;
import org.springframework.data.r2dbc.mapping.R2dbcMappingContext;
import org.springframework.data.r2dbc.mapping.R2dbcSimpleTypeHolder;

@DisplayName("The conditions a listing's filters put on an item")
class ListingFilterConditionsTest {

  private static final Condition READABLE_BY_THE_CALLER = Node__.DELETED_AT.isNull();
  private static final String READABLE_SQL = "\"node\".\"deleted_at\" IS NULL";

  private final QueryRenderer renderer = new QueryRenderer(mappingContextKnowingMetadata(), PostgresDialect.INSTANCE);

  @Test
  @DisplayName("no filter puts no condition")
  void noFilterPutsNoCondition() {
    assertThat(ListingFilterConditions.matching(ListingFilters.NONE, READABLE_BY_THE_CALLER)).isEmpty();
  }

  @Test
  @DisplayName("a size bound also limits the listing to files: a folder has no size of its own")
  void aSizeBoundAlsoLimitsTheListingToFiles() {
    ListingFilters atLeastAHundredBytes = new ListingFilters(
        100L, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of());

    RenderedStatement statement = rendered(atLeastAHundredBytes);

    assertThat(statement.sql()).containsSubsequence(
        " WHERE ", "\"node\".\"kind_rank\" = $1", "\"node\".\"size_bytes\" >= $2");
    assertThat(statement.values()).containsExactly(Node.FILE, 100L);
  }

  @Test
  @DisplayName("the time bounds include their start and exclude their end")
  void theTimeBoundsIncludeTheirStartAndExcludeTheirEnd() {
    Instant from = Instant.parse("2026-03-01T00:00:00Z");
    Instant before = Instant.parse("2026-04-01T00:00:00Z");
    ListingFilters createdAndModifiedInMarch = new ListingFilters(
        null, null, from, before, from, before, List.of(), List.of(), List.of(), null, List.of());

    RenderedStatement statement = rendered(createdAndModifiedInMarch);

    assertThat(statement.sql()).containsSubsequence(
        "\"node\".\"created_at\" >= $1", "\"node\".\"created_at\" < $2",
        "\"node\".\"modified_at\" >= $3", "\"node\".\"modified_at\" < $4");
    assertThat(statement.values()).containsExactly(from, before, from, before);
  }

  @Test
  @DisplayName("media kinds and content types each match any of the values given")
  void mediaKindsAndContentTypesEachMatchAnyOfTheValuesGiven() {
    ListingFilters imagesOrTextOfTwoTypes = new ListingFilters(
        null, null, null, null, null, null, List.of((short) 3, (short) 5), List.of("image/png", "text/plain"),
        List.of(), null, List.of());

    RenderedStatement statement = rendered(imagesOrTextOfTwoTypes);

    assertThat(statement.sql()).containsSubsequence(
        "\"node\".\"media_kind\" IN ($1, $2)", "\"node\".\"content_type\" IN ($3, $4)");
    assertThat(statement.values()).containsExactly((short) 3, (short) 5, "image/png", "text/plain");
  }

  @Test
  @DisplayName("every filter together: size, time, kind and type with the prefix, name, then metadata")
  void everyFilterTogetherComesInOneOrder() {
    Instant from = Instant.parse("2026-03-01T00:00:00Z");
    ListingFilters everyFilter = new ListingFilters(
        100L, null, from, null, null, null, List.of((short) 5), List.of("text/plain"), List.of("text/"), "report",
        List.of(new MetadataPair("project", "apollo")));

    RenderedStatement statement = rendered(everyFilter);

    assertThat(statement.sql()).containsSubsequence(
        "\"node\".\"kind_rank\" =", "\"node\".\"size_bytes\" >=", "\"node\".\"created_at\" >=",
        "\"node\".\"media_kind\" IN", "\"node\".\"content_type\" IN", "\"node\".\"content_type\" LIKE",
        "<%", READABLE_SQL, "jsonb_build_object");
    assertThat(statement.values()).containsExactly(
        Node.FILE, 100L, from, (short) 5, "text/plain", "text/%", "report", "project", "apollo");
  }

  @Test
  @DisplayName("a metadata pair also requires that the caller may read the item, once for any number of pairs")
  void aMetadataPairAlsoRequiresThatTheCallerMayReadTheItem() {
    ListingFilters twoPairs = new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of(), List.of(), null,
        List.of(new MetadataPair("project", "apollo"), new MetadataPair("status", "draft")));

    RenderedStatement statement = rendered(twoPairs);

    assertThat(statement.sql()).containsOnlyOnce(READABLE_SQL);
    assertThat(statement.sql().indexOf(READABLE_SQL)).isLessThan(statement.sql().indexOf("jsonb_build_object"));
    assertThat(statement.values()).containsExactly("project", "apollo", "status", "draft");
  }

  @Test
  @DisplayName("without a metadata pair the caller's right to read is not asked for")
  void withoutAMetadataPairTheRightToReadIsNotAskedFor() {
    ListingFilters bySearchText = new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of(), List.of(), "report", List.of());

    RenderedStatement statement = rendered(bySearchText);

    assertThat(statement.sql()).doesNotContain(READABLE_SQL);
    assertThat(statement.values()).containsExactly("report");
  }

  @Test
  @DisplayName("a content-type prefix matches its wildcard characters as written")
  void aContentTypePrefixMatchesItsWildcardCharactersAsWritten() {
    ListingFilters byPrefix = new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of(), List.of("text/x_50%\\"), null, List.of());

    RenderedStatement statement = rendered(byPrefix);

    assertThat(statement.sql()).endsWith(" WHERE \"node\".\"content_type\" LIKE $1");
    assertThat(statement.values()).containsExactly("text/x\\_50\\%\\\\%");
  }

  @Test
  @DisplayName("content-type prefixes match any of them, in parentheses, so the or cannot widen past the listing's and")
  void contentTypePrefixesMatchAnyOfThemInParentheses() {
    ListingFilters imagesOrTexts = new ListingFilters(
        100L, null, null, null, null, null, List.of(), List.of(), List.of("text/", "image/"), null, List.of());

    RenderedStatement statement = rendered(imagesOrTexts);

    assertThat(statement.sql()).endsWith(
        " AND ((\"node\".\"content_type\" LIKE $3) OR (\"node\".\"content_type\" LIKE $4))");
    assertThat(statement.values()).containsExactly((short) 1, 100L, "image/%", "text/%");
  }

  @Test
  @DisplayName("every tag asked for is its own subquery on the item, the name bound and folded by the database")
  void everyTagAskedForIsItsOwnSubquery() {
    RenderedStatement statement = rendered(filteredBy(new TagFilter(List.of("Urgent", "Paid"), List.of(), false)));

    assertThat(statement.sql()).containsSubsequence(
        READABLE_SQL, "exists (", "carried.node_id = \"node\".\"node_id\"", "node_name_key($1::text)",
        " AND ", "exists (", "node_name_key($2::text)");
    assertThat(statement.sql()).containsOnlyOnce(READABLE_SQL);
    assertThat(statement.values()).containsExactly("Paid", "Urgent");
  }

  @Test
  @DisplayName("any of several tags is one condition in parentheses, so the or cannot widen past the listing's and")
  void anyOfSeveralTagsIsOneConditionInParentheses() {
    TagFilter keptAndUrgentOrPaid = new TagFilter(List.of("Kept"), List.of("Urgent", "Paid"), false);

    RenderedStatement statement = rendered(filteredBy(keptAndUrgentOrPaid));

    assertThat(statement.sql()).containsSubsequence(
        READABLE_SQL, "node_name_key($1::text)", " AND ((", "node_name_key($2::text)", ") OR (",
        "node_name_key($3::text)");
    assertThat(statement.sql()).endsWith("))");
    assertThat(statement.values()).containsExactly("Kept", "Paid", "Urgent");
  }

  @Test
  @DisplayName("untagged asks that the item has no link at all, and that the caller may read it")
  void untaggedAsksThatTheItemHasNoLink() {
    RenderedStatement statement = rendered(filteredBy(new TagFilter(List.of(), List.of(), true)));

    assertThat(statement.sql()).containsSubsequence(READABLE_SQL, "not exists (", "from item_tag carried");
    assertThat(statement.sql()).doesNotContain("node_name_key");
    assertThat(statement.values()).isEmpty();
  }

  private static ListingFilters filteredBy(TagFilter tags) {
    return new ListingFilters(
        null, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of(), false, tags);
  }

  private static R2dbcMappingContext mappingContextKnowingMetadata() {
    R2dbcMappingContext mappingContext = new R2dbcMappingContext();
    mappingContext.setSimpleTypeHolder(new SimpleTypeHolder(Set.of(UserMetadata.class), R2dbcSimpleTypeHolder.HOLDER));

    return mappingContext;
  }

  private RenderedStatement rendered(ListingFilters filters) {
    FluentSelect<Node> matchingItems = FluentSelect.from(Node__.ENTITY);

    for (Condition condition : ListingFilterConditions.matching(filters, READABLE_BY_THE_CALLER)) {
      matchingItems = matchingItems.where(condition);
    }

    return renderer.render(matchingItems);
  }
}

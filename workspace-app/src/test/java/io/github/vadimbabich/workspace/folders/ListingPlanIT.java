package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ListingRequests.TOP_LEVEL;
import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.descendantsPath;
import static io.github.vadimbabich.workspace.support.ListingRequests.pageAt;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.StatementLog;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// The driver logs no bound values here, so each captured statement is planned as a generic plan; it reaches the
// server as a string literal, because the driver refuses to send parameter markers it has no values for.
@WorkspaceIntegrationTest
@DisplayName("Keyset listing plans at scale")
class ListingPlanIT {

  private static final int TOP_LEVEL_FOLDERS = 5_000;
  private static final String POLICY_INDEX = "access_policy_node_id_attributes_key";
  private static final int CHILDREN = 20_000;
  private static final String LISTING_INDEX = ListingOrder.NAME_ASCENDING.indexName().orElseThrow();
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final List<OfferedOrder> EVERY_ORDER_BESIDES_THE_DEFAULT = List.of(
      new OfferedOrder("-name", ListingOrder.NAME_DESCENDING),
      new OfferedOrder("size", ListingOrder.SIZE_ASCENDING),
      new OfferedOrder("-size", ListingOrder.SIZE_DESCENDING),
      new OfferedOrder("size,-name", ListingOrder.SIZE_ASCENDING_NAME_DESCENDING),
      new OfferedOrder("-size,-name", ListingOrder.SIZE_DESCENDING_NAME_DESCENDING),
      new OfferedOrder("modified", ListingOrder.MODIFIED_ASCENDING),
      new OfferedOrder("-modified", ListingOrder.MODIFIED_DESCENDING),
      new OfferedOrder("modified,-name", ListingOrder.MODIFIED_ASCENDING_NAME_DESCENDING),
      new OfferedOrder("-modified,-name", ListingOrder.MODIFIED_DESCENDING_NAME_DESCENDING),
      new OfferedOrder("type", ListingOrder.TYPE_ASCENDING),
      new OfferedOrder("-type", ListingOrder.TYPE_DESCENDING),
      new OfferedOrder("type,-name", ListingOrder.TYPE_ASCENDING_NAME_DESCENDING),
      new OfferedOrder("-type,-name", ListingOrder.TYPE_DESCENDING_NAME_DESCENDING));
  private static final String GENERIC_PLAN_FUNCTION = """
      create or replace function generic_plan_of(statement text) returns json language plpgsql as $$
      declare
        plan json;
      begin
        execute 'explain (generic_plan, format json) ' || statement into plan;
        return plan;
      end
      $$
      """;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long bigFolder;
  private String bigFolderChildren;

  @BeforeEach
  void seedThousandsOfTopLevelFoldersAndChildren() {
    fixtures.seedAcme();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select 1, %d, 0, 'top-' || lpad(top::text, 5, '0'), 'seed', 'seed'
        from generate_series(1, %d) as top
        """.formatted(fixtures.rootOf(ACME), TOP_LEVEL_FOLDERS));
    bigFolder = fixtures.idOf(ACME, "top-00001");
    bigFolderChildren = childrenPath(bigFolder);
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        select 1, %d, case when child <= %d then 0 else 1 end, 'child-' || lpad(child::text, 5, '0'), 'seed', 'seed'
        from generate_series(1, %d) as child
        """.formatted(bigFolder, CHILDREN / 10, CHILDREN));
    fixtures.run("analyze node");
    fixtures.run("analyze acl.access_policy");
    fixtures.run(GENERIC_PLAN_FUNCTION);
  }

  @Test
  @DisplayName("keyset: the top level, the root's children, pages on the listing index unsorted, first and second page")
  void theTopLevelPagesReadAnOrderedIndexWithoutSorting() {
    NodePage firstPage;
    String firstPageStatement;

    try (StatementLog statementLog = StatementLog.open()) {
      firstPage = pageAt(client, TOP_LEVEL, alice());
      firstPageStatement = listingStatementOf(statementLog);
    }

    String secondPageStatement = secondPageStatementAfter(TOP_LEVEL, firstPage);

    for (String pageStatement : List.of(firstPageStatement, secondPageStatement)) {
      StepVerifier.create(planOf(pageStatement))
          .assertNext(plan -> {
            assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort");
            assertThat(indexNamesOf(plan)).as("plan %s", plan).contains(LISTING_INDEX);
          })
          .verifyComplete();
    }
  }

  @Test
  @DisplayName("keyset: a children second page seeks with the row comparison in the index condition, not a filter")
  void aChildrenSecondPageSeeksWithTheRowComparisonInTheIndexCondition() {
    NodePage firstPage = pageAt(client, bigFolderChildren, alice());
    String secondPageStatement = secondPageStatementAfter(bigFolderChildren, firstPage);

    StepVerifier.create(planOf(secondPageStatement))
        .assertNext(plan -> {
          JsonNode listingScan = listingIndexScanOf(plan);

          assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort");
          assertThat(listingScan.path("Index Cond").asString())
              .as("plan %s", plan)
              .contains("ROW(kind_rank, name, node_id) >");
          assertThat(listingScan.path("Filter").asString("")).as("plan %s", plan).doesNotContain("kind_rank");
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a folder whose children mostly carry a hiding policy still pages unsorted, on the policy index")
  void aSparselyVisibleFolderPagesOnTheListingAndPolicyIndexes() {
    fixtures.run("""
        insert into acl.access_policy (company_id, node_id, attributes, level)
        select 1, node_id, '{}', 0 from node where parent_id = %d and name < 'child-19950'
        """.formatted(bigFolder));
    fixtures.run("analyze acl.access_policy");
    String sparsePageStatement;

    try (StatementLog statementLog = StatementLog.open()) {
      NodePage sparsePage = pageAt(client, bigFolderChildren, alice());
      sparsePageStatement = listingStatementOf(statementLog);

      assertThat(sparsePage.getItems()).first().extracting(Node::getName).isEqualTo("child-19950");
    }

    StepVerifier.create(planOf(sparsePageStatement))
        .assertNext(plan -> {
          assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort");
          assertThat(sequentiallyScannedTablesOf(plan)).as("plan %s", plan).isSubsetOf("app_user");
          assertThat(indexNamesOf(plan)).as("plan %s", plan).contains(LISTING_INDEX, POLICY_INDEX);
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("keyset: a filtered second page still seeks on its order's index, unsorted, the filter applied to the rows")
  void aFilteredSecondPageStillSeeksOnItsOrdersIndex() {
    String filteredChildren = bigFolderChildren + "?sizeLte=0";
    NodePage firstPage = pageAt(client, filteredChildren, alice());
    String secondPageStatement = secondPageStatementAfter(filteredChildren, firstPage);

    StepVerifier.create(planOf(secondPageStatement))
        .assertNext(plan -> {
          assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort", "Incremental Sort");
          assertThat(listingIndexScanOf(plan).path("Index Cond").asString()).as("plan %s", plan).contains("ROW(");
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a page filtered by two content-type prefixes plans exactly as a page filtered by one")
  void aPageFilteredByTwoPrefixesPlansAsAPageFilteredByOne() {
    fixtures.run("""
        update node set content_type = case when node_id %% 2 = 0 then 'image/png' else 'text/plain' end
        where parent_id = %d and kind_rank = 1
        """.formatted(bigFolder));
    fixtures.run("analyze node");

    String onePrefixPage = secondPageStatementOf(bigFolderChildren + "?contentTypePrefix=image/");
    String twoPrefixesPage =
        secondPageStatementOf(bigFolderChildren + "?contentTypePrefix=image/&contentTypePrefix=text/");

    StepVerifier.create(planOf(onePrefixPage).zipWhen(_ -> planOf(twoPrefixesPage)))
        .assertNext(plans -> assertThat(nodeTypesOf(plans.getT2())).isEqualTo(nodeTypesOf(plans.getT1())))
        .verifyComplete();
  }

  private String secondPageStatementOf(String filteredChildren) {
    NodePage firstPage = pageAt(client, filteredChildren, alice());

    return secondPageStatementAfter(filteredChildren, firstPage);
  }

  @Test
  @DisplayName("search: as the application role under row security, the name match filters the folder's rows")
  void asTheApplicationRoleTheNameMatchFiltersTheFoldersRows() {
    String searchStatement;

    try (StatementLog statementLog = StatementLog.open()) {
      pageAt(client, bigFolderChildren + "?q=child-00042", alice());
      searchStatement = listingStatementOf(statementLog);
    }

    StepVerifier.create(planOf(searchStatement))
        .assertNext(plan -> {
          JsonNode listedRows = scanAliased(plan, "node");
          String rowConditions = listedRows.path("Index Cond").asString("") + listedRows.path("Filter").asString("");

          assertThat(rowConditions).as("plan %s", plan).containsPattern("parent_id = \\$\\d+");
          assertThat(listedRows.path("Filter").asString("")).as("plan %s", plan).contains("<% name");
          assertThat(ListingOrder.CLOSEST_MATCH.indexName()).isEmpty();
        })
        .verifyComplete();
  }

  // A factory, not a parameterized test: the cases only read, so they share one seeding instead of one each.
  @TestFactory
  @DisplayName("keyset: each offered order's second page seeks on its own index, unsorted")
  Stream<DynamicTest> eachOfferedOrdersSecondPageSeeksOnItsOwnIndex() {
    return EVERY_ORDER_BESIDES_THE_DEFAULT.stream()
        .map(this::secondPageTestOf);
  }

  private DynamicTest secondPageTestOf(OfferedOrder offered) {
    return DynamicTest.dynamicTest("sort=" + offered.sort(), () -> secondPageSeeksOnItsOwnIndex(offered));
  }

  private void secondPageSeeksOnItsOwnIndex(OfferedOrder offered) {
    String sortedChildren = bigFolderChildren + "?sort=" + offered.sort();
    NodePage firstPage = pageAt(client, sortedChildren, alice());
    String secondPageStatement = secondPageStatementAfter(sortedChildren, firstPage);

    StepVerifier.create(planOf(secondPageStatement))
        .assertNext(plan -> {
          JsonNode orderScan = indexScanOf(plan, offered.order().indexName().orElseThrow());

          assertThat(nodeTypesOf(plan)).as("plan %s", plan).doesNotContain("Sort", "Incremental Sort");
          assertThat(orderScan.path("Index Cond").asString()).as("plan %s", plan).contains("ROW(");
        })
        .verifyComplete();
  }

  @Test
  @DisplayName("a subtree page walks the subtree once: the root is found by its id and feeds one function scan")
  void aSubtreePageWalksTheSubtreeOnce() {
    String subtreePageStatement;

    try (StatementLog statementLog = StatementLog.open()) {
      pageAt(client, descendantsPath(bigFolder), alice());
      subtreePageStatement = listingStatementOf(statementLog);
    }

    StepVerifier.create(planOf(subtreePageStatement))
        .assertNext(plan -> {
          assertThat(scanAliased(plan, "start").path("Index Cond").asString())
              .as("plan %s", plan)
              .contains("node_id = ");
          assertThat(nodeTypesOf(plan)).as("plan %s", plan).containsOnlyOnce("Function Scan");
        })
        .verifyComplete();
  }

  private String secondPageStatementAfter(String pathAndQuery, NodePage firstPage) {
    assertThat(firstPage.getNextCursor()).as("the first page of %s has a next cursor", pathAndQuery).isNotBlank();

    String cursorSeparator = "?";
    if (pathAndQuery.contains("?")) {
      cursorSeparator = "&";
    }

    try (StatementLog statementLog = StatementLog.open()) {
      pageAt(client, pathAndQuery + cursorSeparator + "cursor=" + firstPage.getNextCursor(), alice());
      return listingStatementOf(statementLog);
    }
  }

  // Planned as the application role with a caller's settings: the tables' owner bypasses row security, and its
  // plans can use what the application's cannot.
  private Mono<JsonNode> planOf(String statement) {
    String statementLiteral = "'" + statement.replace("'", "''") + "'";
    CallerSettings aliceOfAcme = new CallerSettings(ALICE, 1, attributesOf(ALICE), 5, false);

    return callers.readAs(aliceOfAcme, "select generic_plan_of(" + statementLiteral + ")::text",
            row -> Objects.requireNonNull(row.get(0, String.class)))
        .single()
        .map(planJson -> JSON.readTree(planJson).get(0).get("Plan"));
  }

  private static String listingStatementOf(StatementLog statementLog) {
    List<String> listingStatements = new ArrayList<>();

    for (String statement : statementLog.selects()) {
      if (statement.contains("_permission") && statement.contains("ORDER BY")) {
        listingStatements.add(statement);
      }
    }

    assertThat(listingStatements).as("the page's listing statement").hasSize(1);
    return listingStatements.getFirst();
  }

  private static JsonNode listingIndexScanOf(JsonNode plan) {
    return indexScanOf(plan, LISTING_INDEX);
  }

  private static JsonNode scanAliased(JsonNode plan, String alias) {
    for (JsonNode planNode : planNodesOf(plan)) {
      if (planNode.path("Alias").asString("").equals(alias)) {
        return planNode;
      }
    }

    throw new AssertionError("no scan aliased " + alias + " in " + plan);
  }

  private static JsonNode indexScanOf(JsonNode plan, String indexName) {
    for (JsonNode planNode : planNodesOf(plan)) {
      if (planNode.path("Index Name").asString("").equals(indexName)) {
        return planNode;
      }
    }

    throw new AssertionError("no scan of " + indexName + " in " + plan);
  }

  private static List<String> nodeTypesOf(JsonNode plan) {
    List<String> nodeTypes = new ArrayList<>();

    for (JsonNode planNode : planNodesOf(plan)) {
      nodeTypes.add(planNode.path("Node Type").asString());
    }

    return nodeTypes;
  }

  // The few rows of app_user are rightly read by a sequential scan; no other table may be.
  private static List<String> sequentiallyScannedTablesOf(JsonNode plan) {
    List<String> scannedTables = new ArrayList<>();

    for (JsonNode planNode : planNodesOf(plan)) {
      if (planNode.path("Node Type").asString().equals("Seq Scan")) {
        scannedTables.add(planNode.path("Relation Name").asString());
      }
    }

    return scannedTables;
  }

  private static List<String> indexNamesOf(JsonNode plan) {
    List<String> indexNames = new ArrayList<>();

    for (JsonNode planNode : planNodesOf(plan)) {
      if (planNode.has("Index Name")) {
        indexNames.add(planNode.path("Index Name").asString());
      }
    }

    return indexNames;
  }

  private static List<JsonNode> planNodesOf(JsonNode plan) {
    List<JsonNode> planNodes = new ArrayList<>();
    planNodes.add(plan);

    for (JsonNode childPlan : plan.path("Plans")) {
      planNodes.addAll(planNodesOf(childPlan));
    }

    return planNodes;
  }

  private record OfferedOrder(String sort, ListingOrder order) {
  }
}

package io.github.vadimbabich.workspace.support;

import io.github.vadimbabich.workspace.config.CallerSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plans a statement captured from the driver. The driver logs no bound values, so the plan is a generic one; the
 * statement reaches the server as a string literal, because the driver refuses parameter markers it has no values for.
 */
public final class GenericPlan {

  private static final JsonMapper JSON = JsonMapper.builder().build();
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

  private GenericPlan() {
  }

  public static void createFunctionIn(FixtureDatabase fixtures) {
    fixtures.run(GENERIC_PLAN_FUNCTION);
  }

  /**
   * Planned as the application role with a caller's settings: the tables' owner bypasses row security, and its plans
   * can use what the application's cannot.
   */
  public static Mono<JsonNode> of(String statement, CallerDatabase callers, CallerSettings caller) {
    String statementLiteral = "'" + statement.replace("'", "''") + "'";

    return callers.readAs(caller, "select generic_plan_of(" + statementLiteral + ")::text",
            row -> Objects.requireNonNull(row.get(0, String.class)))
        .single()
        .map(planJson -> JSON.readTree(planJson).get(0).get("Plan"));
  }

  public static List<String> nodeTypesOf(JsonNode plan) {
    List<String> nodeTypes = new ArrayList<>();

    for (JsonNode planNode : planNodesOf(plan)) {
      nodeTypes.add(planNode.path("Node Type").asString());
    }

    return nodeTypes;
  }

  public static List<String> indexNamesOf(JsonNode plan) {
    List<String> indexNames = new ArrayList<>();

    for (JsonNode planNode : planNodesOf(plan)) {
      if (planNode.has("Index Name")) {
        indexNames.add(planNode.path("Index Name").asString());
      }
    }

    return indexNames;
  }

  public static List<JsonNode> planNodesOf(JsonNode plan) {
    List<JsonNode> planNodes = new ArrayList<>();
    planNodes.add(plan);

    for (JsonNode childPlan : plan.path("Plans")) {
      planNodes.addAll(planNodesOf(childPlan));
    }

    return planNodes;
  }
}

package io.github.vadimbabich.workspace.access;

import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.attributesOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Readable;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

// The schema does not forbid a folder being its own ancestor; these tests hold that such a row cannot keep a statement
// running. The statement timeout makes an endless walk fail the test instead of occupying the shared database.
@WorkspaceIntegrationTest
@DisplayName("Two folders that are each other's parent do not keep a statement running")
class ParentCycleIT {

  // Above the walk down's cost on a cycle: a thousand levels, each walking a thousand folders up, took 7 s on a
  // workstation after a large test and more than 15 s on a CI runner.
  private static final String STATEMENT_TIMEOUT_MILLIS = "60000";

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long loopA;

  @BeforeEach
  void seedTwoFoldersThatAreEachOthersParent() {
    fixtures.seedAcme();
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'loop-a', 'seed', 'seed')
        """.formatted(fixtures.rootOf(ACME)));
    loopA = fixtures.idOf(ACME, "loop-a");
    fixtures.run("""
        insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
        values (1, %d, 0, 'loop-b', 'seed', 'seed')
        """.formatted(loopA));
    long loopB = fixtures.idOf(ACME, "loop-b");
    fixtures.run("update node set parent_id = %d where node_id = %d".formatted(loopB, loopA));
    fixtures.writePolicy(loopA, "{}", 4);
    fixtures.writePolicy(loopB, "{}", 4);
  }

  @Test
  @DisplayName("the permission of a folder on the cycle is computed: the walk up its path ends")
  void thePermissionOfAFolderOnTheCycleIsComputed() {
    Flux<Boolean> visibility = readAsAlice(
        "select visible from acl.node_permission where node_id = " + loopA,
        row -> row.get(0, Boolean.class));

    StepVerifier.create(visibility).expectNextCount(1).verifyComplete();
  }

  @Test
  @Timeout(90)
  @DisplayName("the walk down from a folder on the cycle is refused, naming the depth it gave up at")
  void theWalkDownFromAFolderOnTheCycleIsRefused() {
    Flux<Long> itemsBelow = readAsAlice(
        "select count(*) from acl.subtree_permission_of(" + loopA + ")",
        row -> row.get(0, Long.class));

    StepVerifier.create(itemsBelow)
        .expectErrorSatisfies(refusal -> assertThat(refusal).hasMessageContaining("levels deep"))
        .verify();
  }

  private <T> Flux<T> readAsAlice(String query, Function<Readable, T> rowMapping) {
    Map<String, String> settings = new HashMap<>(
        CallerDatabase.settingsOf(ALICE, 1, attributesOf(ALICE), "5"));
    settings.put("statement_timeout", STATEMENT_TIMEOUT_MILLIS);

    return callers.readWithSettings(settings, query, rowMapping);
  }
}

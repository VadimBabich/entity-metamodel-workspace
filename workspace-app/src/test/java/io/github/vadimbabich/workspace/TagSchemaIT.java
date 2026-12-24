package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.RecordedChange.json;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.RecordedChange;
import io.github.vadimbabich.workspace.support.SqlStates;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The tags of a company and of its items")
class TagSchemaIT {

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  private long report;
  private long invoice;

  @BeforeEach
  void seedTwoFiles() {
    long folder = fixtures.seedAcmeWithFolder("Papers");

    fixtures.insertChildren(folder, "kind_rank, name", "(1, 'report'), (1, 'invoice')");
    report = fixtures.idOf(ACME, "report");
    invoice = fixtures.idOf(ACME, "invoice");
  }

  @Test
  @DisplayName("two tags of one company cannot differ only by case")
  void twoTagsOfOneCompanyCannotDifferOnlyByCase() {
    tag("Urgent");

    assertThatThrownBy(() -> tag("urgent"))
        .satisfies(SqlStates.refusedWith(SqlStates.UNIQUE_VIOLATION));
  }

  @Test
  void anotherCompanyHasTheSameNameAsItsOwnTag() {
    tag("Urgent");
    fixtures.insertGlobex();

    fixtures.run("insert into tag (company_id, name, created_by) values (2, 'urgent', 'seed')");

    assertThat(fixtures.rowsOf("tag")).isEqualTo(2);
  }

  @Test
  void anItemCarriesATagOnce() {
    attach(report, tag("Urgent"));

    assertThatThrownBy(() -> attach(report, idOfTag("Urgent")))
        .satisfies(SqlStates.refusedWith(SqlStates.UNIQUE_VIOLATION));
  }

  @Test
  void anItemCarriesOnlyTagsOfItsOwnCompany() {
    fixtures.insertGlobex();
    fixtures.run("insert into tag (company_id, name, created_by) values (2, 'Urgent', 'seed')");

    assertThatThrownBy(() -> attach(report, idOfTag("Urgent")))
        .satisfies(SqlStates.refusedWith(SqlStates.FOREIGN_KEY_VIOLATION));
  }

  @Test
  @DisplayName("a tag that no item carries any more is gone")
  void aTagNoItemCarriesAnyMoreIsGone() {
    long urgent = tag("Urgent");
    attach(report, urgent);
    attach(invoice, urgent);

    detach(report, urgent);
    assertThat(fixtures.rowsOf("tag")).isOne();

    detach(invoice, urgent);
    assertThat(fixtures.rowsOf("tag")).isZero();
  }

  @Test
  @DisplayName("a tag being attached elsewhere outlives the removal of what was its last link")
  void aTagBeingAttachedElsewhereOutlivesTheRemovalOfItsLastLink() {
    long urgent = tag("Urgent");
    attach(report, urgent);

    Mono<Long> tagsAfterTheRemoval = fixtures.answeredOnceTheOtherCommitted(
        attaching(invoice, urgent),
        () -> {
          detach(report, urgent);

          return fixtures.rowsOf("tag");
        });

    FixtureDatabase.expectAnswer(tagsAfterTheRemoval, 1L);
    assertThat(fixtures.rowsOf("item_tag where node_id = " + invoice)).isOne();
  }

  @Test
  @DisplayName("a purge removes an item's links, and the tags only it carried")
  void aPurgeRemovesAnItemsLinksAndTheTagsOnlyItCarried() {
    long urgent = tag("Urgent");
    long paid = tag("Paid");
    attach(report, urgent);
    attach(report, paid);
    attach(invoice, paid);

    fixtures.trash(report);
    fixtures.run("delete from purgeable_item where node_id = " + report);

    assertThat(fixtures.rowsOf("node where node_id = " + report)).isZero();
    assertThat(fixtures.rowsOf("item_tag")).isOne();
    assertThat(fixtures.rowsOf("tag where name = 'Paid'")).isOne();
    assertThat(fixtures.rowsOf("tag")).isOne();
  }

  @Test
  void anItemIsNotDeletedFromUnderItsTags() {
    attach(report, tag("Urgent"));

    assertThatThrownBy(() -> fixtures.run("delete from node where node_id = " + report))
        .satisfies(SqlStates.refusedWith(SqlStates.RESTRICT_VIOLATION));
  }

  @Test
  void aCompanySeesOnlyItsOwnTagsAndLinks() {
    attach(report, tag("Urgent"));
    fixtures.insertGlobex();

    StepVerifier.create(rowsSeenBy(1, "tag")).expectNext(1L).verifyComplete();
    StepVerifier.create(rowsSeenBy(2, "tag")).expectNext(0L).verifyComplete();
    StepVerifier.create(rowsSeenBy(1, "item_tag")).expectNext(1L).verifyComplete();
    StepVerifier.create(rowsSeenBy(2, "item_tag")).expectNext(0L).verifyComplete();
  }

  @Test
  @DisplayName("a tag set on an item and removed from it is recorded each time with the item and the tag's name")
  void aTagSetAndRemovedIsRecordedWithItsItemAndName() {
    long urgent = tag("Urgent");
    fixtures.forgetRecordedChanges();

    attach(report, urgent);
    detach(report, urgent);

    RecordedChange.allIn(fixtures)
        .as(StepVerifier::create)
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsOnly("tag");
          assertThat(recordedChanges).extracting(RecordedChange::itemId).containsOnly(report);
          assertThat(recordedChanges).extracting(RecordedChange::action).containsExactly("create", "delete");
          assertThat(recordedChanges).extracting(RecordedChange::changes).containsExactly(
              json("""
                  {"name": {"new": "Urgent"}}
                  """),
              json("""
                  {"name": {"old": "Urgent"}}
                  """));
        })
        .verifyComplete();
  }

  @Test
  void theOwningRolesTruncationOfTheLinksIsRecorded() {
    fixtures.forgetRecordedChanges();

    fixtures.run("truncate item_tag");

    RecordedChange.allIn(fixtures)
        .as(StepVerifier::create)
        .assertNext(recordedChanges -> {
          assertThat(recordedChanges).extracting(RecordedChange::subject).containsExactly("tag");
          assertThat(recordedChanges).extracting(RecordedChange::action).containsExactly("truncate");
        })
        .verifyComplete();
  }

  private long tag(String name) {
    fixtures.run("insert into tag (company_id, name, created_by) values (1, '%s', 'seed')".formatted(name));

    return idOfTag(name);
  }

  private long idOfTag(String name) {
    return fixtures.longSelectedBy("select max(tag_id) from tag where name = :name", Map.of("name", name));
  }

  private void attach(long itemId, long tagId) {
    fixtures.run(attaching(itemId, tagId));
  }

  private static String attaching(long itemId, long tagId) {
    return """
        insert into item_tag (company_id, node_id, tag_id, attached_by)
        select company_id, node_id, %d, 'seed' from node where node_id = %d
        """.formatted(tagId, itemId);
  }

  private void detach(long itemId, long tagId) {
    fixtures.run("delete from item_tag where node_id = %d and tag_id = %d".formatted(itemId, tagId));
  }

  private Flux<Long> rowsSeenBy(long companyId, String table) {
    Map<String, String> settings = CallerDatabase.settingsOf("system:test", companyId, "{}", "0");
    List<String> knownTables = List.of("tag", "item_tag");

    assertThat(knownTables).contains(table);

    return callers.readWithSettings(settings, "select count(*) from " + table, row -> row.get(0, Long.class));
  }
}

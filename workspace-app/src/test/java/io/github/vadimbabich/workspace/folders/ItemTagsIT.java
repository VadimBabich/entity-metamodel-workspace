package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_LIST;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_READ;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswer;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.expectAnswerThat;
import static io.github.vadimbabich.workspace.support.ListingRequests.A_TAG_OF_NO_ITEM;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.currentTagOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ListingRequests.statusOf;
import static io.github.vadimbabich.workspace.support.ListingRequests.tagAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.tagsPath;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_NAME;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.ITEM_NOT_FOUND;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PRECONDITION_FAILED;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TAGS_BUSY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TAG_NAME_TOO_LONG;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TOO_MANY_TAGS_IN_COMPANY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TOO_MANY_TAGS_ON_ITEM;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.ALICE;
import static io.github.vadimbabich.workspace.support.TestCallers.DEFAULT_SUBJECT;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.CompanyTag;
import io.github.vadimbabich.workspace.contract.model.ItemTags;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@WorkspaceIntegrationTest
@DisplayName("An item's tags")
class ItemTagsIT {

  private static final int MOST_TAGS_OF_AN_ITEM = 5;
  private static final int MOST_TAGS_OF_A_COMPANY = 12;
  private static final int LONGEST_NAME = 64;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long papers;
  private long report;
  private long invoice;

  // The default policy gives everyone delete, and so write.
  @BeforeEach
  void seedAFolderHoldingTwoFiles() {
    papers = fixtures.seedAcmeWithFolder("Papers");

    fixtures.insertChildren(papers, "kind_rank, name", "(1, 'report.pdf'), (1, 'invoice.pdf')");
    report = fixtures.idOf(ACME, "report.pdf");
    invoice = fixtures.idOf(ACME, "invoice.pdf");
  }

  @Test
  void anItemNobodyTaggedHasNoTags() {
    assertThat(tagsOf(report)).isEmpty();
  }

  @Test
  @DisplayName("a tag set on a file and on a folder is read back from each")
  void aTagSetIsReadBack() {
    set(report, "Urgent");
    set(papers, "Urgent");

    assertThat(tagsOf(report)).containsExactly("Urgent");
    assertThat(tagsOf(papers)).containsExactly("Urgent");
    assertThat(tagsOf(invoice)).isEmpty();
  }

  @Test
  @DisplayName("Invoice and invoice are one tag, shown as first typed")
  void namesThatDifferOnlyByCaseAreOneTagShownAsFirstTyped() {
    set(report, "Invoice");
    set(invoice, "invoice");
    set(invoice, "INVOICE");

    assertThat(tagsOf(invoice)).containsExactly("Invoice");
    assertThat(fixtures.rowsOf("tag")).isOne();
  }

  @Test
  void settingATagTwiceChangesNothing() {
    set(report, "Urgent");
    set(report, "Urgent");

    assertThat(tagsOf(report)).containsExactly("Urgent");
    assertThat(fixtures.rowsOf("item_tag")).isOne();
  }

  @Test
  @DisplayName("tags are read in the order of their names, whatever their case")
  void tagsAreReadInTheOrderOfTheirNames() {
    set(report, "beta");
    set(report, "Gamma");
    set(report, "Alpha");

    assertThat(tagsOf(report)).containsExactly("Alpha", "beta", "Gamma");
  }

  @Test
  void whiteSpaceAroundANameIsDropped() {
    set(report, "  Urgent ");

    assertThat(tagsOf(report)).containsExactly("Urgent");
  }

  @Test
  @DisplayName("the tag's creator and the link's setter are the caller")
  void theTagsCreatorAndTheLinksSetterAreTheCaller() {
    set(report, "Urgent");

    assertThat(fixtures.rowsOf("tag where created_by = '%s'".formatted(DEFAULT_SUBJECT))).isOne();
    assertThat(fixtures.rowsOf("item_tag where attached_by = '%s'".formatted(DEFAULT_SUBJECT))).isOne();
  }

  @ParameterizedTest
  @ValueSource(strings = {"tab\there", " ", "over\u202eride", "a/b"})
  void aNameOutsideTheRulesIsRefused(String refusedName) {
    expectProblem(settingOf(report, refusedName, acmeMember()), HttpStatus.BAD_REQUEST, INVALID_NAME);

    assertThat(fixtures.rowsOf("tag")).isZero();
  }

  @Test
  @DisplayName("a name holding a character Unicode has not assigned is refused, by the database that folds names")
  void aNameHoldingAnUnassignedCharacterIsRefused() {
    expectProblem(settingOf(report, "new\u0378", acmeMember()), HttpStatus.BAD_REQUEST, INVALID_NAME);

    assertThat(fixtures.rowsOf("tag")).isZero();
  }

  @Test
  void aNameLongerThanATagsNameMayBeIsRefused() {
    set(report, "x".repeat(LONGEST_NAME));

    expectProblem(
        settingOf(report, "x".repeat(LONGEST_NAME + 1), acmeMember()),
        HttpStatus.UNPROCESSABLE_CONTENT, TAG_NAME_TOO_LONG);
  }

  @Test
  @DisplayName("an item takes as many tags as an item may carry, and not one more")
  void anItemTakesNoMoreTagsThanAnItemMayCarry() {
    setTagsNumbered(report, MOST_TAGS_OF_AN_ITEM);

    expectProblem(
        settingOf(report, "one too many", acmeMember()), HttpStatus.UNPROCESSABLE_CONTENT, TOO_MANY_TAGS_ON_ITEM);

    assertThat(tagsOf(report)).hasSize(MOST_TAGS_OF_AN_ITEM);
    assertThat(fixtures.rowsOf("tag")).isEqualTo(MOST_TAGS_OF_AN_ITEM);
  }

  @Test
  @DisplayName("an item that carries as many tags as it may is still given one it has")
  void anItemAtItsLimitIsStillGivenATagItHas() {
    setTagsNumbered(report, MOST_TAGS_OF_AN_ITEM);

    set(report, "TAG 0");

    assertThat(tagsOf(report)).hasSize(MOST_TAGS_OF_AN_ITEM);
  }

  @Test
  @DisplayName("a company takes as many tags as a company may have, and not one more; a tag it has is still set")
  void aCompanyTakesNoMoreTagsThanACompanyMayHave() {
    List<Long> files = seededFiles(3);
    setTagsNumbered(files.get(0), 0, 5);
    setTagsNumbered(files.get(1), 5, 5);
    setTagsNumbered(files.get(2), 10, 2);

    expectProblem(
        settingOf(files.get(2), "one too many", acmeMember()),
        HttpStatus.UNPROCESSABLE_CONTENT, TOO_MANY_TAGS_IN_COMPANY);
    set(files.get(2), "tag 0");

    assertThat(fixtures.rowsOf("tag")).isEqualTo(MOST_TAGS_OF_A_COMPANY);
    assertThat(tagsOf(files.get(2))).containsExactly("tag 0", "tag 10", "tag 11");
  }

  @Test
  @DisplayName("a tag set while another change holds the company's tags for too long is refused, to be tried again")
  void aTagSetWhileTheCompanysTagsAreHeldTooLongIsRefused() {
    Connection otherChange = connectionHoldingTheTagsOfAcme();

    try {
      WebTestClient.ResponseSpec answer = settingOf(report, "Urgent", acmeMember());

      answer.expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "1");
      expectProblem(answer, HttpStatus.SERVICE_UNAVAILABLE, TAGS_BUSY);
    } finally {
      FixtureDatabase.close(otherChange).block();
    }

    assertThat(tagsOf(report)).isEmpty();
  }

  @Test
  @DisplayName("a tag removed while another change holds the company's tags for too long is refused, and stays")
  void aTagRemovedWhileTheCompanysTagsAreHeldTooLongIsRefused() {
    set(report, "Urgent");
    String urgent = idOfTag(report, "Urgent");
    Connection otherChange = connectionHoldingTheTagsOfAcme();

    try {
      WebTestClient.ResponseSpec answer = removalOf(report, urgent, acmeMember());

      answer.expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "1");
      expectProblem(answer, HttpStatus.SERVICE_UNAVAILABLE, TAGS_BUSY);
    } finally {
      FixtureDatabase.close(otherChange).block();
    }

    assertThat(tagsOf(report)).containsExactly("Urgent");
  }

  @Test
  @DisplayName("another company's tags do not count toward a company's limit, and are not its tags")
  void anotherCompanysTagsAreNotACompanysTags() {
    fixtures.insertGlobex();
    fixtures.run("""
        insert into tag (company_id, name, created_by)
        select 2, 'tag ' || number, 'seed' from generate_series(1, %d) as number
        """.formatted(MOST_TAGS_OF_A_COMPANY));

    set(report, "TAG 1");

    assertThat(tagsOf(report)).containsExactly("TAG 1");
  }

  @Test
  @DisplayName("a removed tag leaves the item and stays on the others; removed from the last, it is gone")
  void aRemovedTagLeavesTheItemAndIsGoneWithItsLastItem() {
    set(report, "Urgent");
    set(invoice, "Urgent");

    remove(report, "Urgent");

    assertThat(tagsOf(report)).isEmpty();
    assertThat(tagsOf(invoice)).containsExactly("Urgent");

    remove(invoice, "Urgent");

    assertThat(fixtures.rowsOf("tag")).isZero();
  }

  @Test
  @DisplayName("removing a tag the item does not have, or the company does not have, changes nothing and succeeds")
  void removingATagTheItemDoesNotHaveChangesNothing() {
    set(invoice, "Urgent");
    String urgent = idOfTag(invoice, "Urgent");

    removalOf(report, urgent, acmeMember()).expectStatus().isNoContent();
    removalOf(report, "987654321", acmeMember()).expectStatus().isNoContent();

    assertThat(tagsOf(invoice)).containsExactly("Urgent");
  }

  @Test
  void aTagIdThatIsNoIdentifierIsRefused() {
    expectProblem(removalOf(report, "no.id", acmeMember()), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  @DisplayName("setting a tag answers with the item's tags and the ETag a read of them gives")
  void settingATagAnswersWithTheItemsTags() {
    set(report, "Paid");

    WebTestClient.ResponseSpec answer = settingOf(report, "Urgent", acmeMember());
    String answeredETag = answer.expectStatus().isOk().returnResult(Void.class).getResponseHeaders().getETag();

    assertThat(answeredETag).isEqualTo(tagsTagOf(report));
    assertThat(tagsOf(report)).containsExactly("Paid", "Urgent");
  }

  @Test
  @DisplayName("a replacement leaves exactly the tags sent, and answers as a read does, with the same ETag")
  void aReplacementLeavesExactlyTheTagsSent() {
    set(report, "Old");
    set(report, "Kept");

    ItemTags answered = replaced(report, "kept", "New", "new", " New ");

    assertThat(namesOf(answered)).containsExactly("Kept", "New");
    assertThat(tagsOf(report)).containsExactly("Kept", "New");
    assertThat(fixtures.rowsOf("tag where name = 'Old'")).isZero();
  }

  @Test
  void aReplacementAnswersWithTheETagARead() {
    String answeredTag = replacementOf(report, acmeMember(), "Urgent")
        .expectStatus().isOk()
        .returnResult(Void.class)
        .getResponseHeaders().getETag();

    assertThat(answeredTag).isEqualTo(tagsTagOf(report));
  }

  @Test
  @DisplayName("a tag a replacement keeps stays set by who set it")
  void aKeptTagStaysSetByWhoSetIt() {
    set(report, "Kept");

    replacementOf(report, alice(), "Kept", "New").expectStatus().isOk();

    assertThat(fixtures.rowsOf("item_tag where attached_by = '%s'".formatted(DEFAULT_SUBJECT))).isOne();
    assertThat(fixtures.rowsOf("item_tag where attached_by = '%s'".formatted(ALICE))).isOne();
  }

  @Test
  void aReplacementWithNoTagsRemovesThemAll() {
    set(report, "Urgent");

    assertThat(namesOf(replaced(report))).isEmpty();
    assertThat(fixtures.rowsOf("tag")).isZero();
  }

  @Test
  @DisplayName("a replacement of more tags than an item may carry is refused whole")
  void aReplacementOfTooManyTagsIsRefusedWhole() {
    set(report, "Urgent");

    expectProblem(
        replacementOf(report, acmeMember(), "1", "2", "3", "4", "5", "6"),
        HttpStatus.UNPROCESSABLE_CONTENT, TOO_MANY_TAGS_ON_ITEM);

    assertThat(tagsOf(report)).containsExactly("Urgent");
    assertThat(fixtures.rowsOf("tag")).isOne();
  }

  @Test
  @DisplayName("a company at its limit replaces a tag only one item carries with a new one")
  void aCompanyAtItsLimitReplacesATagOnlyOneItemCarries() {
    List<Long> files = seededFiles(3);
    setTagsNumbered(files.get(0), 0, 5);
    setTagsNumbered(files.get(1), 5, 5);
    setTagsNumbered(files.get(2), 10, 2);

    assertThat(namesOf(replaced(files.get(2), "tag 10", "brand new"))).containsExactly("brand new", "tag 10");
    assertThat(fixtures.rowsOf("tag")).isEqualTo(MOST_TAGS_OF_A_COMPANY);
  }

  @Test
  @DisplayName("a replacement under the ETag of the tags as they are succeeds; under an older one it changes nothing")
  void aConditionalReplacementHappensOnlyWhileTheTagsAreAsRead() {
    set(report, "Urgent");
    String tagRead = tagsTagOf(report);

    set(report, "Paid");

    expectProblem(
        conditionalReplacementOf(report, tagRead, "Mine"), HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
    assertThat(tagsOf(report)).containsExactly("Paid", "Urgent");

    conditionalReplacementOf(report, tagsTagOf(report), "Mine").expectStatus().isOk();
    assertThat(tagsOf(report)).containsExactly("Mine");
  }

  @Test
  void aReplacementUnderAnETagOfNothingIsRefused() {
    expectProblem(
        conditionalReplacementOf(report, A_TAG_OF_NO_ITEM, "Mine"),
        HttpStatus.PRECONDITION_FAILED, PRECONDITION_FAILED);
  }

  @Test
  @DisplayName("the ETag of an item's tags changes with them, and the item's own ETag does not")
  void theETagOfTheTagsChangesWithThemAndTheItemsDoesNot() {
    String tagsBefore = tagsTagOf(report);
    String itemBefore = currentTagOf(client, report, acmeMember());

    set(report, "Urgent");

    assertThat(tagsTagOf(report)).isNotEqualTo(tagsBefore);
    assertThat(currentTagOf(client, report, acmeMember())).isEqualTo(itemBefore);
  }

  @Test
  @DisplayName("a body that is no list of names is refused")
  void aBodyThatIsNoListOfNamesIsRefused() {
    expectProblem(replacementWith(report, "{}"), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    expectProblem(replacementWith(report, "{\"tags\": [null]}"), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    expectProblem(replacementWith(report, "{\"tags\": [\"a\\tb\"]}"), HttpStatus.BAD_REQUEST, INVALID_NAME);
    expectProblem(settingWith(report, "{}"), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    expectProblem(settingWith(report, "{\"name\": \"\"}"), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @Test
  @DisplayName("a caller who may read an item reads its tags and changes none")
  void aReaderReadsTheTagsAndChangesNone() {
    set(report, "Urgent");
    fixtures.writePolicy(report, EVERYONE, LEVEL_READ);

    assertThat(tagsOf(report)).containsExactly("Urgent");
    expectProblem(settingOf(report, "Mine", acmeMember()), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(removalOf(report, idOfTag(report, "Urgent"), acmeMember()), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(replacementOf(report, acmeMember(), "Mine"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    assertThat(tagsOf(report)).containsExactly("Urgent");
  }

  @Test
  @DisplayName("a caller who may only list an item does not read its tags")
  void aListerDoesNotReadTheTags() {
    set(report, "Urgent");
    fixtures.writePolicy(report, EVERYONE, LEVEL_LIST);

    expectProblem(client, tagsPath(report), acmeMember(), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  @DisplayName("an item the caller may not see, or of another company, is not found")
  void anItemTheCallerMayNotSeeIsNotFound() {
    fixtures.writePolicy(report, EVERYONE, LEVEL_NONE);
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy(GLOBEX);
    JwtMutator globexMember = memberOf(GLOBEX, "sub-globex");

    expectProblem(client, tagsPath(report), acmeMember(), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(settingOf(report, "Mine", acmeMember()), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(settingOf(invoice, "Mine", globexMember), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(removalOf(invoice, "1", globexMember), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(replacementOf(invoice, globexMember, "Mine"), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
  }

  @Test
  @DisplayName("without the write role no tag is changed, and without the read role none is read")
  void theRolesOfTheOperationsAreRequired() {
    JwtMutator reader = holdingOnly(acmeMember(), "list", "read");
    JwtMutator lister = holdingOnly(acmeMember(), "list");

    expectProblem(settingOf(report, "Mine", reader), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(removalOf(report, "1", reader), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(replacementOf(report, reader, "Mine"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
    expectProblem(client, tagsPath(report), lister, HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  @DisplayName("a trashed item's tags are not changed")
  void aTrashedItemsTagsAreNotChanged() {
    set(report, "Urgent");
    String urgent = idOfTag(report, "Urgent");
    fixtures.trash(report);

    expectProblem(settingOf(report, "Mine", acmeMember()), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(removalOf(report, urgent, acmeMember()), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    expectProblem(replacementOf(report, acmeMember(), "Mine"), HttpStatus.NOT_FOUND, ITEM_NOT_FOUND);
    assertThat(fixtures.rowsOf("item_tag")).isOne();
  }

  @Test
  @DisplayName("a tag set while the item is being trashed waits for the trash and then finds no item")
  void aTagSetWhileTheItemIsTrashedWaitsAndFindsNoItem() {
    Mono<HttpStatus> statusBehindTheTrash = fixtures.answeredOnceTheOtherCommitted(
        FixtureDatabase.trashing(report),
        () -> statusOf(settingOf(report, "Urgent", acmeMember())));

    expectAnswer(statusBehindTheTrash, HttpStatus.NOT_FOUND);
    assertThat(fixtures.rowsOf("item_tag")).isZero();
  }

  @RepeatedTest(3)
  @DisplayName("of more tags set at once than an item may carry, exactly as many as it may carry are set")
  void theLimitOfAnItemIsExactUnderConcurrency() {
    int requests = MOST_TAGS_OF_AN_ITEM * 2;

    expectAnswerThat(statusesOfSettingAtOnce(Collections.nCopies(requests, report)), statuses -> {
      assertThat(statuses).filteredOn(HttpStatus.OK::equals).hasSize(MOST_TAGS_OF_AN_ITEM);
      assertThat(statuses).filteredOn(HttpStatus.UNPROCESSABLE_CONTENT::equals)
          .hasSize(requests - MOST_TAGS_OF_AN_ITEM);
    });

    assertThat(fixtures.rowsOf("item_tag")).isEqualTo(MOST_TAGS_OF_AN_ITEM);
    assertThat(fixtures.rowsOf("tag")).isEqualTo(MOST_TAGS_OF_AN_ITEM);
  }

  @RepeatedTest(3)
  @DisplayName("of more new tags set at once than a company may have, exactly as many as it may have are created")
  void theLimitOfACompanyIsExactUnderConcurrency() {
    List<Long> files = seededFiles(MOST_TAGS_OF_A_COMPANY + 4);

    expectAnswerThat(statusesOfSettingAtOnce(files), statuses -> {
      assertThat(statuses).filteredOn(HttpStatus.OK::equals).hasSize(MOST_TAGS_OF_A_COMPANY);
      assertThat(statuses).filteredOn(HttpStatus.UNPROCESSABLE_CONTENT::equals).hasSize(4);
    });

    assertThat(fixtures.rowsOf("tag")).isEqualTo(MOST_TAGS_OF_A_COMPANY);
  }

  @RepeatedTest(3)
  @DisplayName("one new name set on many items at once becomes one tag on all of them")
  void oneNewNameSetOnManyItemsAtOnceBecomesOneTag() {
    List<Long> files = seededFiles(8);
    List<Mono<HttpStatus>> settings = new ArrayList<>();

    for (long file : files) {
      settings.add(statusOnceAnswered(file, "Shared"));
    }

    expectAnswerThat(Flux.merge(settings).collectList(), statuses ->
        assertThat(statuses).containsOnly(HttpStatus.OK));

    assertThat(fixtures.rowsOf("tag")).isOne();
    assertThat(fixtures.rowsOf("item_tag")).isEqualTo(8);
  }

  private Mono<List<HttpStatus>> statusesOfSettingAtOnce(List<Long> items) {
    List<Mono<HttpStatus>> settings = new ArrayList<>();

    for (int number = 0; number < items.size(); number++) {
      settings.add(statusOnceAnswered(items.get(number), "tag " + number));
    }

    return Flux.merge(settings).collectList();
  }

  private Connection connectionHoldingTheTagsOfAcme() {
    Connection otherChange = Objects.requireNonNull(fixtures.openConnection().block());
    String tagsHeld = "select pg_advisory_xact_lock(2, %d)".formatted(fixtures.companyIdOf(ACME));

    FixtureDatabase.execute(otherChange, "begin").block();
    FixtureDatabase.execute(otherChange, tagsHeld).block();

    return otherChange;
  }

  private Mono<HttpStatus> statusOnceAnswered(long itemId, String name) {
    return Mono.fromCallable(() -> statusOf(settingOf(itemId, name, acmeMember())))
        .subscribeOn(Schedulers.boundedElastic());
  }

  private List<Long> seededFiles(int count) {
    List<Long> files = new ArrayList<>();

    for (int number = 0; number < count; number++) {
      String name = "file-" + number;

      fixtures.insertChildren(papers, "kind_rank, name", "(1, '%s')".formatted(name));
      files.add(fixtures.idOf(ACME, name));
    }

    return files;
  }

  private void setTagsNumbered(long itemId, int count) {
    setTagsNumbered(itemId, 0, count);
  }

  private void setTagsNumbered(long itemId, int first, int count) {
    for (int number = first; number < first + count; number++) {
      set(itemId, "tag " + number);
    }
  }

  private List<String> tagsOf(long itemId) {
    return namesOf(bodyAt(client, tagsPath(itemId), acmeMember(), ItemTags.class));
  }

  private String idOfTag(long itemId, String name) {
    for (CompanyTag tag : bodyAt(client, tagsPath(itemId), acmeMember(), ItemTags.class).getTags()) {
      if (tag.getName().equals(name)) {
        return tag.getId();
      }
    }

    throw new AssertionError("the item has no tag " + name);
  }

  private static List<String> namesOf(ItemTags itemTags) {
    List<String> names = new ArrayList<>();

    for (CompanyTag tag : itemTags.getTags()) {
      names.add(tag.getName());
    }

    return names;
  }

  private String tagsTagOf(long itemId) {
    return tagAt(client, tagsPath(itemId), acmeMember());
  }

  private void set(long itemId, String name) {
    settingOf(itemId, name, acmeMember()).expectStatus().isOk();
  }

  private void remove(long itemId, String name) {
    removalOf(itemId, idOfTag(itemId, name), acmeMember()).expectStatus().isNoContent();
  }

  private WebTestClient.ResponseSpec settingOf(long itemId, String name, JwtMutator caller) {
    return client.mutateWith(caller).post().uri(tagsPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(Map.of("name", name))
        .exchange();
  }

  private WebTestClient.ResponseSpec settingWith(long itemId, String body) {
    return client.mutateWith(acmeMember()).post().uri(tagsPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange();
  }

  private WebTestClient.ResponseSpec removalOf(long itemId, String wireTagId, JwtMutator caller) {
    return client.mutateWith(caller).delete().uri(tagsPath(itemId) + "/{tagId}", wireTagId).exchange();
  }

  private ItemTags replaced(long itemId, String... names) {
    ItemTags answered = replacementOf(itemId, acmeMember(), names)
        .expectStatus().isOk()
        .expectBody(ItemTags.class)
        .returnResult().getResponseBody();

    return Objects.requireNonNull(answered);
  }

  private WebTestClient.ResponseSpec replacementOf(long itemId, JwtMutator caller, String... names) {
    return requestAt(itemId, caller, tags(names)).exchange();
  }

  private WebTestClient.ResponseSpec replacementWith(long itemId, String body) {
    return requestAt(itemId, acmeMember(), body).exchange();
  }

  private WebTestClient.ResponseSpec conditionalReplacementOf(long itemId, String ifMatch, String... names) {
    return requestAt(itemId, acmeMember(), tags(names))
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .exchange();
  }

  private WebTestClient.RequestHeadersSpec<?> requestAt(long itemId, JwtMutator caller, String body) {
    return client.mutateWith(caller).put().uri(tagsPath(itemId))
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body);
  }

  private static String tags(String... names) {
    List<String> quotedNames = new ArrayList<>();

    for (String name : names) {
      quotedNames.add("\"" + name + "\"");
    }

    return "{\"tags\": [" + String.join(", ", quotedNames) + "]}";
  }
}

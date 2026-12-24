package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.FixtureDatabase.EVERYONE;
import static io.github.vadimbabich.workspace.support.FixtureDatabase.LEVEL_NONE;
import static io.github.vadimbabich.workspace.support.ListingRequests.TAGS;
import static io.github.vadimbabich.workspace.support.ListingRequests.bodyAt;
import static io.github.vadimbabich.workspace.support.ListingRequests.expectProblem;
import static io.github.vadimbabich.workspace.support.ProblemTypes.INVALID_REQUEST;
import static io.github.vadimbabich.workspace.support.ProblemTypes.PERMISSION_DENIED;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.acmeMember;
import static io.github.vadimbabich.workspace.support.TestCallers.holdingOnly;
import static io.github.vadimbabich.workspace.support.TestCallers.memberOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.CompanyTag;
import io.github.vadimbabich.workspace.contract.model.TagPage;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

@WorkspaceIntegrationTest
@DisplayName("A company's tags")
class CompanyTagsIT {

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  private long report;

  @BeforeEach
  void seedAFileWithTags() {
    long papers = fixtures.seedAcmeWithFolder("Papers");

    fixtures.insertChildren(papers, "kind_rank, name", "(1, 'report.pdf')");
    report = fixtures.idOf(ACME, "report.pdf");
  }

  @Test
  @DisplayName("the tags are listed in the order of their names, whatever their case, each with its id")
  void theTagsAreListedInTheOrderOfTheirNames() {
    tagTheReport("invoice", "Urgent", "Paid", "50% off");

    TagPage page = pageAt(TAGS);

    assertThat(namesOf(page)).containsExactly("50% off", "invoice", "Paid", "Urgent");
    assertThat(page.getItems()).allSatisfy(tag -> assertThat(tag.getId()).isNotBlank());
    assertThat(page.getHasNext()).isFalse();
  }

  @Test
  void aCompanyWithoutTagsHasAnEmptyPage() {
    TagPage page = pageAt(TAGS);

    assertThat(page.getItems()).isEmpty();
    assertThat(page.getHasNext()).isFalse();
  }

  @Test
  @DisplayName("a prefix lists the tags whose name begins with it, in any case")
  void aPrefixListsTheTagsWhoseNameBeginsWithIt() {
    tagTheReport("Invoice", "invalid", "Paid", "Reinvoice");

    assertThat(namesOf(pageAt(TAGS + "?prefix=INV"))).containsExactly("invalid", "Invoice");
    assertThat(namesOf(pageAt(TAGS + "?prefix=x"))).isEmpty();
  }

  @Test
  @DisplayName("a percent sign, an underscore and a backslash in a prefix stand for themselves")
  void theCharactersOfAPatternStandForThemselvesInAPrefix() {
    tagTheReport("50% off", "50 euros", "a_b", "axb", "c\\d");

    assertThat(namesOf(pageAt(TAGS + "?prefix={prefix}", "50%"))).containsExactly("50% off");
    assertThat(namesOf(pageAt(TAGS + "?prefix={prefix}", "a_"))).containsExactly("a_b");
    assertThat(namesOf(pageAt(TAGS + "?prefix={prefix}", "c\\"))).containsExactly("c\\d");
    assertThat(namesOf(pageAt(TAGS + "?prefix={prefix}", "%"))).isEmpty();
  }

  @Test
  @DisplayName("pages follow one another in the order of the names, and the last says no further one holds tags")
  void pagesFollowOneAnother() {
    tagTheReport("a", "b", "c", "d", "e");

    TagPage first = pageAt(TAGS + "?size=2");
    TagPage third = pageAt(TAGS + "?size=2&page=2");

    assertThat(namesOf(first)).containsExactly("a", "b");
    assertThat(first.getHasNext()).isTrue();
    assertThat(first.getPage()).isZero();
    assertThat(first.getSize()).isEqualTo(2);
    assertThat(namesOf(third)).containsExactly("e");
    assertThat(third.getHasNext()).isFalse();
  }

  @Test
  @DisplayName("a tag on an item the caller may not see is listed too: names belong to the company")
  void aTagOnAnItemTheCallerMayNotSeeIsListed() {
    tagTheReport("Urgent");
    fixtures.writePolicy(report, EVERYONE, LEVEL_NONE);

    assertThat(namesOf(pageAt(TAGS))).containsExactly("Urgent");
  }

  @Test
  void anotherCompanysTagsAreNotListed() {
    tagTheReport("Urgent");
    fixtures.insertGlobex();
    fixtures.writeDefaultPolicy(GLOBEX);
    JwtMutator globexMember = memberOf(GLOBEX, "sub-globex");

    assertThat(bodyAt(client, TAGS, globexMember, TagPage.class).getItems()).isEmpty();
  }

  @Test
  void aTagNoItemCarriesAnyMoreIsNotListed() {
    tagTheReport("Urgent");

    fixtures.run("delete from item_tag");

    assertThat(namesOf(pageAt(TAGS))).isEmpty();
  }

  @Test
  void theReadRoleIsRequired() {
    expectProblem(client, TAGS, holdingOnly(acmeMember(), "list"), HttpStatus.FORBIDDEN, PERMISSION_DENIED);
  }

  @Test
  void aParameterOutsideItsBoundsIsRefused() {
    expectProblem(client, TAGS + "?size=101", acmeMember(), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    expectProblem(client, TAGS + "?prefix=", acmeMember(), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
    expectProblem(client, TAGS + "?q=Urgent", acmeMember(), HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u0000", "a\u0000"})
  @DisplayName("a prefix holding a NUL, which no stored text can hold, is refused")
  void aPrefixHoldingANulIsRefused(String prefixWithANul) {
    WebTestClient.ResponseSpec answer = client.mutateWith(acmeMember()).get()
        .uri(TAGS + "?prefix={prefix}", prefixWithANul)
        .exchange();

    expectProblem(answer, HttpStatus.BAD_REQUEST, INVALID_REQUEST);
  }

  private void tagTheReport(String... names) {
    for (String name : names) {
      fixtures.sql("insert into tag (company_id, name, created_by) values (1, :name, 'seed')")
          .bind("name", name)
          .then()
          .block();
    }

    fixtures.run("""
        insert into item_tag (company_id, node_id, tag_id, attached_by)
        select 1, %d, tag_id, 'seed' from tag
        """.formatted(report));
  }

  private TagPage pageAt(String pathAndQuery, Object... uriVariables) {
    TagPage page = client.mutateWith(acmeMember()).get().uri(pathAndQuery, uriVariables).exchange()
        .expectStatus().isOk()
        .expectBody(TagPage.class)
        .returnResult().getResponseBody();

    assertThat(page).isNotNull();

    return page;
  }

  private static List<String> namesOf(TagPage page) {
    List<String> names = new ArrayList<>();

    for (CompanyTag tag : page.getItems()) {
      names.add(tag.getName());
    }

    return names;
  }
}

package io.github.vadimbabich.workspace.support;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.Node;
import io.github.vadimbabich.workspace.contract.model.NodePage;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;
import org.springframework.test.web.reactive.server.WebTestClient;

public final class ListingRequests {

  public static final String TOP_LEVEL = "/api/v1/top-level-folders";
  public static final String SHARED_ITEMS = "/api/v1/me/shared-items";
  public static final String TRASH = "/api/v1/trash";
  public static final String TAGS = "/api/v1/tags";
  public static final String USER_STATUS_CHANGES = "/api/v1/user-status-changes";
  public static final String OWN_USAGE = "/api/v1/me/usage";
  public static final String COMPANY_USAGE = "/api/v1/company/usage";
  public static final String USER_USAGE = "/api/v1/company/user-usage";
  public static final String COMPANY_STORAGE_LIMIT = "/api/v1/company/storage-limit";
  public static final String USER_STORAGE_LIMIT_CHANGES = "/api/v1/user-storage-limit-changes";
  public static final String AUDIT_RECORDS = "/api/v1/audit-records";
  public static final String OWN_AUDIT_RECORDS = "/api/v1/me/audit-records";
  public static final MediaType MERGE_PATCH = MediaType.valueOf("application/merge-patch+json");
  public static final String A_TAG_OF_NO_ITEM = "\"0000000000000000000000\"";

  private ListingRequests() {
  }

  public static String wireIdOf(long fixtureId) {
    return String.valueOf(fixtureId);
  }

  public static String childrenPath(long folderId) {
    return childrenPath(wireIdOf(folderId));
  }

  public static String childrenPath(String wireFolderId) {
    return "/api/v1/folders/" + wireFolderId + "/children";
  }

  public static String descendantsPath(long folderId) {
    return "/api/v1/folders/" + wireIdOf(folderId) + "/descendants";
  }

  public static String treePath(long folderId) {
    return "/api/v1/folders/" + wireIdOf(folderId) + "/tree";
  }

  public static String itemPath(long itemId) {
    return "/api/v1/items/" + wireIdOf(itemId);
  }

  public static String policiesPath(long itemId) {
    return policiesPath(wireIdOf(itemId));
  }

  public static String policiesPath(String wireItemId) {
    return "/api/v1/items/" + wireItemId + "/policies";
  }

  public static String tagsPath(long itemId) {
    return itemPath(itemId) + "/tags";
  }

  public static String ownerPath(long itemId) {
    return "/api/v1/items/" + wireIdOf(itemId) + "/owner";
  }

  public static String copiesPath(long itemId) {
    return "/api/v1/items/" + wireIdOf(itemId) + "/copies";
  }

  public static String restorationPath(long itemId) {
    return TRASH + "/" + wireIdOf(itemId) + "/restoration";
  }

  public static String trashedItemPath(long itemId) {
    return TRASH + "/" + wireIdOf(itemId);
  }

  public static String operationPath(String wireOperationId) {
    return "/api/v1/operations/" + wireOperationId;
  }

  public static String userStatusChange(String subject, String status) {
    return "{\"subject\": \"%s\", \"status\": \"%s\"}".formatted(subject, status);
  }

  public static String filesPath(long folderId) {
    return "/api/v1/folders/" + wireIdOf(folderId) + "/files";
  }

  public static String contentPath(long fileId) {
    return "/api/v1/files/" + wireIdOf(fileId) + "/content";
  }

  public static String thumbnailPath(long fileId) {
    return "/api/v1/files/" + wireIdOf(fileId) + "/thumbnail";
  }

  public static String contentPath(long fileId, long versionId) {
    return versionsPath(fileId) + "/" + wireIdOf(versionId) + "/content";
  }

  public static String versionsPath(long fileId) {
    return "/api/v1/files/" + wireIdOf(fileId) + "/versions";
  }

  public static NodePage pageAt(WebTestClient client, String pathAndQuery, JwtMutator caller) {
    return bodyAt(client, pathAndQuery, caller, NodePage.class);
  }

  public static <T> T bodyAt(WebTestClient client, String pathAndQuery, JwtMutator caller, Class<T> bodyType) {
    T body = client.mutateWith(caller).get().uri(pathAndQuery).exchange()
        .expectStatus().isOk()
        .expectBody(bodyType)
        .returnResult().getResponseBody();

    assertThat(body).isNotNull();

    return body;
  }

  public static String tagAt(WebTestClient client, String pathAndQuery, JwtMutator caller) {
    String tag = client.mutateWith(caller).get().uri(pathAndQuery).exchange()
        .expectStatus().isOk()
        .returnResult(Void.class)
        .getResponseHeaders().getETag();

    assertThat(tag).isNotNull();

    return tag;
  }

  public static String currentTagOf(WebTestClient client, long itemId, JwtMutator caller) {
    return tagAt(client, itemPath(itemId), caller);
  }

  public static void expectRefusal(WebTestClient client, String pathAndQuery, JwtMutator caller, String problemType) {
    expectProblem(client, pathAndQuery, caller, HttpStatus.BAD_REQUEST, problemType);
  }

  public static void expectProblem(
      WebTestClient client, String pathAndQuery, JwtMutator caller, HttpStatus status, String problemType) {
    expectProblem(client.mutateWith(caller).get().uri(pathAndQuery).exchange(), status, problemType);
  }

  public static void expectProblem(WebTestClient.ResponseSpec response, HttpStatus status, String problemType) {
    response
        .expectStatus().isEqualTo(status)
        .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody().jsonPath("$.type").isEqualTo(problemType);
  }

  public static HttpStatus statusOf(WebTestClient.ResponseSpec response) {
    int statusCode = response.returnResult(Void.class).getStatus().value();

    return HttpStatus.valueOf(statusCode);
  }

  public static List<Node> everyPageOf(WebTestClient client, String pathAndQuery, JwtMutator caller) {
    List<Node> items = new ArrayList<>();
    String separator = "?";

    if (pathAndQuery.contains("?")) {
      separator = "&";
    }

    String cursor = null;

    do {
      String pageQuery = pathAndQuery;

      if (cursor != null) {
        pageQuery = pathAndQuery + separator + "cursor=" + cursor;
      }

      NodePage page = pageAt(client, pageQuery, caller);

      items.addAll(page.getItems());
      cursor = page.getNextCursor();
    } while (cursor != null);

    return items;
  }

  public static List<String> namesWalking(WebTestClient client, String pathAndQuery, JwtMutator caller) {
    List<String> names = new ArrayList<>();

    for (Node item : everyPageOf(client, pathAndQuery, caller)) {
      names.add(item.getName());
    }

    return names;
  }

  public static List<String> namesOf(NodePage page) {
    List<String> names = new ArrayList<>();

    for (Node item : page.getItems()) {
      names.add(item.getName());
    }

    return names;
  }
}

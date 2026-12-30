package io.github.vadimbabich.workspace.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.contract.model.AuditOutcome;
import io.github.vadimbabich.workspace.contract.model.AuditRecordPage;
import io.github.vadimbabich.workspace.contract.model.AuditSubjectKind;
import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.github.vadimbabich.workspace.domain.AuditRecord;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("The JSON of an audit record")
class AuditRepresentationsTest {

  private static final JsonMapper JSON = JsonMapper.builder()
      .findAndAddModules()
      .build();

  @Test
  @DisplayName("a refused request without an item has its code, and no member for what it has not")
  void aRefusedRequestHasItsCodeAndNoMemberForWhatItHasNot() {
    AuditRecord refusal = new AuditRecord(
        12L, Instant.parse("2026-05-06T07:08:09.123456Z"), 1L, "sub-alice", "trace-1", "request", "read", "refused",
        "permission-denied", null, null, null, new AuditMembers(Map.of()), new AuditMembers(Map.of("path", "/x")), 7);

    assertThat(jsonOf(refusal)).isEqualTo(JSON.readTree("""
        {"id": "12", "recordedAt": "2026-05-06T07:08:09.123456Z", "actor": {"subject": "sub-alice"},
         "requestId": "trace-1", "subjectKind": "REQUEST", "action": "READ", "outcome": "REFUSED",
         "problemCode": "permission-denied", "changes": [], "details": {"path": "/x"}}
        """));
  }

  @Test
  @DisplayName("an id among the changed columns is text as everywhere else, and other numbers and objects stay as stored")
  void onlyAnIdAmongTheChangedColumnsBecomesText() {
    Map<String, @Nullable Object> changes = new LinkedHashMap<>();
    changes.put("parent_id", Map.of("old", 7, "new", 8_000_000_000L));
    changes.put("version_id", Map.of("new", 9));
    changes.put("size_bytes", Map.of("old", 10));
    changes.put("attributes", Map.of("new", Map.of("sub", "sub-heidi")));

    assertThat(jsonOf(changeOf(changes)).get("changes")).isEqualTo(JSON.readTree("""
        [{"name": "parent_id", "old": "7", "new": "8000000000"}, {"name": "version_id", "new": "9"},
         {"name": "size_bytes", "old": 10}, {"name": "attributes", "new": {"sub": "sub-heidi"}}]
        """));
  }

  @Test
  void aRecordOfAPolicyNamesTheItemAndThePolicy() {
    JsonNode policyChange = jsonOf(changeOf(Map.of()));

    assertThat(policyChange.get("itemId").asString()).isEqualTo("5");
    assertThat(policyChange.get("policyId").asString()).isEqualTo("6");
  }

  @Test
  void aChangeWithoutAnOldAndANewValueIsAnError() {
    AuditRecord malformed = changeOf(Map.of("name", "Plans"));

    assertThatThrownBy(() -> jsonOf(malformed))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("name");
  }

  @Test
  @DisplayName("a change of a user's limit names the user, and by subject alone when the company does not know them")
  void aChangeOfAUsersLimitNamesTheUser() {
    AuditRecord limitChange = new AuditRecord(
        14L, Instant.EPOCH, 1L, "sub-admin", null, "storage-limit", "update", "succeeded", null, null, null,
        "sub-heidi", new AuditMembers(Map.of("limit_bytes", Map.of("new", 1_000))), new AuditMembers(Map.of()), 8);

    assertThat(jsonOf(limitChange)).isEqualTo(JSON.readTree("""
        {"id": "14", "recordedAt": "1970-01-01T00:00:00Z", "actor": {"subject": "sub-admin"},
         "subjectKind": "STORAGE_LIMIT", "action": "UPDATE", "outcome": "SUCCEEDED",
         "affectedUser": {"subject": "sub-heidi"}, "changes": [{"name": "limit_bytes", "new": 1000}], "details": {}}
        """));
  }

  @Test
  @DisplayName("a requested word is the stored one in lower case, with a hyphen for each underscore")
  void aRequestedWordIsTheStoredOne() {
    assertThat(AuditRepresentations.storedWordOf(AuditOutcome.REFUSED)).isEqualTo("refused");
    assertThat(AuditRepresentations.storedWordOf(AuditSubjectKind.STORAGE_LIMIT)).isEqualTo("storage-limit");
    assertThat(AuditRepresentations.storedWordOf(null)).isNull();
  }

  private static AuditRecord changeOf(Map<String, @Nullable Object> changes) {
    return new AuditRecord(
        13L, Instant.EPOCH, 1L, "sub-alice", null, "policy", "update", "succeeded", null, 5L, 6L, null,
        new AuditMembers(changes), new AuditMembers(Map.of()), 9);
  }

  private static JsonNode jsonOf(AuditRecord auditRecord) {
    ListedRecord withoutKnownNames = new ListedRecord(auditRecord, Optional.empty(), Optional.empty());
    AuditPage page = new AuditPage(List.of(withoutKnownNames), Optional.of("next"));
    AuditRecordPage representation = AuditRepresentations.pageOf(page);

    assertThat(representation.getNextCursor()).isEqualTo("next");

    return JSON.valueToTree(representation).get("items").get(0);
  }
}

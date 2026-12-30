package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.contract.model.Actor;
import io.github.vadimbabich.workspace.contract.model.AuditAction;
import io.github.vadimbabich.workspace.contract.model.AuditOutcome;
import io.github.vadimbabich.workspace.contract.model.AuditRecordPage;
import io.github.vadimbabich.workspace.contract.model.AuditSubjectKind;
import io.github.vadimbabich.workspace.contract.model.ChangedColumn;
import io.github.vadimbabich.workspace.domain.AuditMembers;
import io.github.vadimbabich.workspace.domain.AuditRecord;
import io.github.vadimbabich.workspace.web.Actors;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

final class AuditRepresentations {

  private static final Set<String> COLUMNS_THAT_HOLD_AN_ID = Set.of("parent_id", "version_id");

  private AuditRepresentations() {
  }

  static AuditRecordPage pageOf(AuditPage page) {
    List<io.github.vadimbabich.workspace.contract.model.AuditRecord> items = new ArrayList<>();

    for (ListedRecord listedRecord : page.records()) {
      items.add(recordOf(listedRecord));
    }

    AuditRecordPage representation = new AuditRecordPage(items);
    page.nextCursor().ifPresent(representation::nextCursor);

    return representation;
  }

  // A deletion loses its columns: a purge also deletes, in the user's name, items hidden from them and policies that
  // say who else had access.
  static AuditRecordPage ownPageOf(AuditPage page) {
    AuditRecordPage representation = pageOf(page);

    for (io.github.vadimbabich.workspace.contract.model.AuditRecord ownRecord : representation.getItems()) {
      if (ownRecord.getAction() == AuditAction.DELETE) {
        ownRecord.setChanges(List.of());
      }
    }

    return representation;
  }

  static @Nullable String storedWordOf(@Nullable Enum<?> requestedWord) {
    if (requestedWord == null) {
      return null;
    }

    return requestedWord.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  static String contractWordOf(String storedWord) {
    return storedWord.toUpperCase(Locale.ROOT).replace('-', '_');
  }

  private static io.github.vadimbabich.workspace.contract.model.AuditRecord recordOf(ListedRecord listedRecord) {
    AuditRecord stored = listedRecord.auditRecord();

    return new io.github.vadimbabich.workspace.contract.model.AuditRecord()
        .id(WireIdentifiers.wireFormOf(Objects.requireNonNull(stored.id())))
        .recordedAt(stored.recordedAt().atOffset(ZoneOffset.UTC))
        .actor(Actors.actorOf(stored.actor(), listedRecord.actorName().orElse(null)))
        .requestId(stored.requestId())
        .subjectKind(AuditSubjectKind.valueOf(contractWordOf(stored.subject())))
        .action(AuditAction.valueOf(contractWordOf(stored.action())))
        .outcome(AuditOutcome.valueOf(contractWordOf(stored.outcome())))
        .problemCode(stored.problemCode())
        .itemId(wireFormOf(stored.itemId()))
        .policyId(wireFormOf(stored.policyId()))
        .affectedUser(affectedUserOf(listedRecord))
        .changes(changedColumnsOf(stored.changes()))
        .details(stored.details().members());
  }

  private static @Nullable Actor affectedUserOf(ListedRecord listedRecord) {
    String affectedSubject = listedRecord.auditRecord().affectedSubject();

    if (affectedSubject == null) {
      return null;
    }

    return Actors.actorOf(affectedSubject, listedRecord.affectedUserName().orElse(null));
  }

  private static List<ChangedColumn> changedColumnsOf(AuditMembers changes) {
    List<ChangedColumn> changedColumns = new ArrayList<>();

    for (Map.Entry<String, @Nullable Object> change : changes.members().entrySet()) {
      changedColumns.add(changedColumnOf(change.getKey(), change.getValue()));
    }

    return changedColumns;
  }

  private static ChangedColumn changedColumnOf(String columnName, @Nullable Object storedChange) {
    if (!(storedChange instanceof Map<?, ?> bothValues)) {
      throw new IllegalStateException("the recorded change of " + columnName + " holds no old and new value");
    }

    ChangedColumn changedColumn = new ChangedColumn(columnName);
    Object oldValue = bothValues.get("old");
    Object newValue = bothValues.get("new");

    // A value set to null would be written as null, not left out.
    if (oldValue != null) {
      changedColumn.old(shownValueOf(columnName, oldValue));
    }

    if (newValue != null) {
      changedColumn._new(shownValueOf(columnName, newValue));
    }

    return changedColumn;
  }

  // The database stores these ids as numbers; everywhere else in the contract an id is opaque text.
  private static Object shownValueOf(String columnName, Object storedValue) {
    if (COLUMNS_THAT_HOLD_AN_ID.contains(columnName) && storedValue instanceof Number storedId) {
      return WireIdentifiers.wireFormOf(storedId.longValue());
    }

    return storedValue;
  }

  private static @Nullable String wireFormOf(@Nullable Long storedId) {
    if (storedId == null) {
      return null;
    }

    return WireIdentifiers.wireFormOf(storedId);
  }
}

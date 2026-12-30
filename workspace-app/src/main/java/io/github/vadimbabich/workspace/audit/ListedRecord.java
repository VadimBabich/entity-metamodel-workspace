package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.domain.AuditRecord;
import io.github.vadimbabich.workspace.query.ActorName;
import java.util.Optional;

record ListedRecord(
    AuditRecord auditRecord, Optional<ActorName> actorName, Optional<ActorName> affectedUserName) {
}

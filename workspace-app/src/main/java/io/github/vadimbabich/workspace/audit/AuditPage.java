package io.github.vadimbabich.workspace.audit;

import java.util.List;
import java.util.Optional;

record AuditPage(List<ListedRecord> records, Optional<String> nextCursor) {
}

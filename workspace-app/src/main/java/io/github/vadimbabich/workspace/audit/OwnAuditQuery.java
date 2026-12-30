package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;

record OwnAuditQuery(long companyId, long appUserId, String subject, Filters filters) {
}

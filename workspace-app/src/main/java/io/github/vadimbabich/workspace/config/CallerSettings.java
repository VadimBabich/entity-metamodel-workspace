package io.github.vadimbabich.workspace.config;

/**
 * Who a transaction runs for, as the access views read it: the caller's {@code sub}, company, attributes as a JSON
 * object, and role level from 0 (no role) to 5 (assign).
 */
public record CallerSettings(String sub, long companyId, String attributesJson, int roleLevel) {
}

package io.github.vadimbabich.workspace.config;

/**
 * Who a transaction runs for, as the access views read it: the caller's {@code sub}, company, attributes as a JSON
 * object, role level from 0 (no role) to 5 (assign), and whether they stand in for the company's inactive owners.
 */
public record CallerSettings(String sub, long companyId, String attributesJson, int roleLevel, boolean standsIn) {
}

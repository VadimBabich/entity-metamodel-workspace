package io.github.vadimbabich.workspace.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;

/**
 * The configuration every integration test shares. A variant starts another context and container, so it raises the
 * context budget.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest(properties = {
    "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + TestTokens.ISSUER,
    "spring.security.oauth2.resourceserver.jwt.audiences=" + TestTokens.AUDIENCE,
    "workspace.listing.cursor-key=workspace-cursor-key-for-integration-tests-only",
    "workspace.security-events.unauthenticated-lines-per-minute=1000000",
    "workspace.jobs.scheduled=false",
    "workspace.tags.per-item=5",
    "workspace.tags.per-company=12"})
@AutoConfigureWebTestClient(timeout = "30s")
@AutoConfigureTracing
@Import({TestDatabase.class, TestStore.class, TestTokens.class, FailingEndpoints.class})
public @interface WorkspaceIntegrationTest {
}

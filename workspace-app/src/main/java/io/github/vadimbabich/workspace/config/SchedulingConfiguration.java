package io.github.vadimbabich.workspace.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// Integration tests switch this off: a job firing between a test's steps would change what the test set up.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "workspace.jobs.scheduled", havingValue = "true", matchIfMissing = true)
class SchedulingConfiguration {
}

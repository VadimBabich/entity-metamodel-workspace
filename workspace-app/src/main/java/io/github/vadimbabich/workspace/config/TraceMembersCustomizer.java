package io.github.vadimbabich.workspace.config;

import ch.qos.logback.classic.spi.ILoggingEvent;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * Writes the tracer's ids as the nested ECS members {@code trace.id} and {@code span.id}, so {@code jq '.trace.id'}
 * reads them; the flat MDC keys are excluded in {@code application.yaml}.
 */
public final class TraceMembersCustomizer implements StructuredLoggingJsonMembersCustomizer<ILoggingEvent> {

  private static final String TRACE_ID = "traceId";
  private static final String SPAN_ID = "spanId";

  @Override
  public void customize(JsonWriter.Members<ILoggingEvent> members) {
    members.add("trace", TraceMembersCustomizer::traceIdOf).whenNotNull().usingMembers(TraceMembersCustomizer::writeId);
    members.add("span", TraceMembersCustomizer::spanIdOf).whenNotNull().usingMembers(TraceMembersCustomizer::writeId);
  }

  private static @Nullable String traceIdOf(ILoggingEvent event) {
    return event.getMDCPropertyMap().get(TRACE_ID);
  }

  private static @Nullable String spanIdOf(ILoggingEvent event) {
    return event.getMDCPropertyMap().get(SPAN_ID);
  }

  private static void writeId(JsonWriter.Members<String> idMembers) {
    idMembers.add("id", id -> id);
  }
}

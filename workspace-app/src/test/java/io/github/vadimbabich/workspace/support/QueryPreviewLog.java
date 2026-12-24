package io.github.vadimbabich.workspace.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Records the previews the repository fragments log for their typed queries while it is open, each split into the
 * statement and its binding lines.
 */
public final class QueryPreviewLog implements AutoCloseable {

  private static final String APPLICATION_LOGGER = "io.github.vadimbabich.workspace";
  private static final String FRAGMENT_LOGGER_SUFFIX = "QueriesImpl";
  private static final String STATEMENT_START = "SELECT ";
  private static final Pattern MARKER = Pattern.compile("\\$\\d+");
  private static final Pattern REDACTED_BINDING = Pattern.compile(" {2}" + MARKER.pattern() + " = <redacted>");

  private final LogCapture previews;

  private QueryPreviewLog(LogCapture previews) {
    this.previews = previews;
  }

  public static QueryPreviewLog open() {
    return new QueryPreviewLog(LogCapture.open(APPLICATION_LOGGER, Level.DEBUG));
  }

  public List<QueryPreview> previews() {
    List<QueryPreview> recordedPreviews = new ArrayList<>();

    for (ILoggingEvent event : previews.events()) {
      if (event.getLoggerName().endsWith(FRAGMENT_LOGGER_SUFFIX)) {
        String sqlPreview = LogCapture.keyValueOf(event, "sqlPreview");
        recordedPreviews.add(QueryPreview.parse(sqlPreview));
      }
    }

    return List.copyOf(recordedPreviews);
  }

  @Override
  public void close() {
    previews.close();
  }

  public record QueryPreview(String statement, List<String> bindingLines) {

    static QueryPreview parse(String preview) {
      List<String> lines = preview.lines().toList();
      String statement = lines.getFirst();

      if (!statement.startsWith(STATEMENT_START)) {
        throw new AssertionError("no SELECT statement in the preview: " + preview);
      }

      List<String> bindingLines = List.copyOf(lines.subList(1, lines.size()));

      return new QueryPreview(statement, bindingLines);
    }

    public List<String> bindingLinesShowingAValue() {
      List<String> linesShowingAValue = new ArrayList<>();

      for (String bindingLine : bindingLines) {
        if (!REDACTED_BINDING.matcher(bindingLine).matches()) {
          linesShowingAValue.add(bindingLine);
        }
      }

      return List.copyOf(linesShowingAValue);
    }

    public int markerCount() {
      Set<String> markers = new HashSet<>();
      Matcher marker = MARKER.matcher(statement);

      while (marker.find()) {
        markers.add(marker.group());
      }

      return markers.size();
    }
  }
}

package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.ListingRequests.childrenPath;
import static io.github.vadimbabich.workspace.support.TestCallers.ACME;
import static io.github.vadimbabich.workspace.support.TestCallers.GLOBEX;
import static io.github.vadimbabich.workspace.support.TestCallers.alice;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.quotas.StorageGaugeRefresh;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.ListingRequests;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.test.StepVerifier;

@WorkspaceIntegrationTest
@DisplayName("The Prometheus exposition: one application tag, latency as a histogram, closed label values")
class MetricsExpositionIT {

  private static final String APPLICATION_TAG = "application=\"workspace\"";
  private static final String UNAUTHORIZED = "401";
  private static final int REFUSED_REQUESTS = 25;
  private static final Pattern LABEL = Pattern.compile("[{,](\\w++)=\"([^\"]*+)\"");

  @Autowired
  PrometheusMeterRegistry registry;

  @Autowired
  WebTestClient client;

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  BeanFactory beans;

  @Test
  @DisplayName("every series carries the application tag the dashboards select on")
  void everySeriesCarriesTheApplicationTag() {
    List<String> untaggedSeries = new ArrayList<>();

    for (String series : seriesLines()) {
      if (!series.contains(APPLICATION_TAG)) {
        untaggedSeries.add(series);
      }
    }

    assertThat(untaggedSeries).isEmpty();
  }

  @Test
  @DisplayName("request latency is a histogram labelled with the route, so a quantile aggregates across instances")
  void requestLatencyIsAHistogramLabelledWithTheRoute() {
    long projects = fixtures.seedAcmeWithFolder("Projects");
    client.mutateWith(alice()).get().uri(childrenPath(projects)).exchange().expectStatus().isOk();

    List<String> routeBuckets = new ArrayList<>();

    for (String series : seriesLines()) {
      boolean childrenBucket = series.startsWith("http_server_requests_seconds_bucket{")
          && series.contains("uri=\"/api/v1/folders/{folderId}/children\"");

      if (childrenBucket) {
        routeBuckets.add(series);
      }
    }

    assertThat(routeBuckets).anyMatch(bucket -> bucket.contains("le=\"+Inf\""));
  }

  @Test
  @DisplayName("the application's own series take label values from closed lists only")
  void theApplicationsOwnSeriesTakeClosedLabelValues() {
    fixtures.seedAcme();
    fixtures.insertGlobex();
    StepVerifier.create(StorageGaugeRefresh.runIn(beans)).verifyComplete();

    Set<String> companyIds = Set.of(
        Long.toString(fixtures.companyIdOf(ACME)), Long.toString(fixtures.companyIdOf(GLOBEX)));
    Map<String, Set<String>> closedLabels = Map.of(
        "application", Set.of("workspace"),
        "order", listingOrderNames(),
        "outcome", Set.of("success", "failure"),
        "tenant", companyIds);
    Set<String> labelledCompanies = new HashSet<>();
    List<String> applicationSeries = new ArrayList<>();

    for (String series : seriesLines()) {
      if (series.startsWith("workspace_")) {
        applicationSeries.add(series);
      }
    }

    assertThat(applicationSeries).isNotEmpty();

    for (String series : applicationSeries) {
      Matcher label = LABEL.matcher(series);

      while (label.find()) {
        assertThat(closedLabels).as(series).containsKey(label.group(1));
        assertThat(closedLabels.get(label.group(1))).as(series).contains(label.group(2));

        if (label.group(1).equals("tenant")) {
          labelledCompanies.add(label.group(2));
        }
      }
    }

    assertThat(labelledCompanies).isEqualTo(companyIds);
  }

  @Test
  @DisplayName("every refused request is counted by its status")
  void everyRefusedRequestIsCountedByItsStatus() {
    long countedBefore = unauthorizedRequestsAnswered();

    for (int refusedRequest = 0; refusedRequest < REFUSED_REQUESTS; refusedRequest++) {
      client.get().uri(ListingRequests.TOP_LEVEL).exchange().expectStatus().isUnauthorized();
    }

    assertThat(unauthorizedRequestsAnswered() - countedBefore).isEqualTo(REFUSED_REQUESTS);
  }

  @Test
  @DisplayName("no disk series, whose path label would describe the container's filesystem")
  void noDiskSeries() {
    assertThat(seriesLines()).noneMatch(series -> series.startsWith("disk_"));
  }

  private long unauthorizedRequestsAnswered() {
    long answered = 0;

    for (Timer statusTimer : registry.find("http.server.requests").tag("status", UNAUTHORIZED).timers()) {
      answered += statusTimer.count();
    }

    return answered;
  }

  private List<String> seriesLines() {
    List<String> seriesLines = new ArrayList<>();

    for (String exposedLine : registry.scrape().lines().toList()) {
      if (!exposedLine.isBlank() && !exposedLine.startsWith("#")) {
        seriesLines.add(exposedLine);
      }
    }

    assertThat(seriesLines).isNotEmpty();

    return seriesLines;
  }

  private static Set<String> listingOrderNames() {
    Set<String> orderNames = new HashSet<>();

    for (ListingOrder order : ListingOrder.values()) {
      orderNames.add(order.name().toLowerCase(Locale.ROOT));
    }

    return orderNames;
  }
}

package io.github.vadimbabich.workspace.quotas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.domain.CompanyStorageFigures;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.micrometer.core.instrument.Meter;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.QueryTimeoutException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("The gauges of stored bytes")
class StorageGaugesTest {

  private static final Duration INTERVAL = Duration.ofSeconds(60);
  private static final int LABELLED_COMPANIES = 10;
  private static final String STORAGE_SERIES = "workspace_storage_";

  private final StorageFigureService figures = mock(StorageFigureService.class);
  private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
  private final StorageGaugeSchedule schedule = scheduleWith(new StorageGaugeProperties(INTERVAL, LABELLED_COMPANIES));

  @Test
  @DisplayName("show the figures of the last refresh, also after a garbage collection and without another read")
  void showTheFiguresOfTheLastRefresh() {
    refreshedWith(List.of(new CompanyStorageFigures(1L, 100, 1_000, 2), new CompanyStorageFigures(7L, 0, 500, 0)));

    System.gc();

    for (int scrape = 0; scrape < 2; scrape++) {
      assertThat(storageSeries()).containsExactlyInAnyOrder(
          "workspace_storage_used_bytes{tenant=\"1\"} 100.0",
          "workspace_storage_used_bytes{tenant=\"7\"} 0.0",
          "workspace_storage_quota_bytes{tenant=\"1\"} 1000.0",
          "workspace_storage_quota_bytes{tenant=\"7\"} 500.0",
          "workspace_storage_users_near_limit{tenant=\"1\"} 2.0",
          "workspace_storage_users_near_limit{tenant=\"7\"} 0.0");
    }

    verify(figures, times(1)).figuresOfEveryCompany();
    verifyNoMoreInteractions(figures);
  }

  @Test
  void aRefreshReplacesTheFiguresOfTheOneBefore() {
    refreshedWith(List.of(new CompanyStorageFigures(1L, 100, 1_000, 2)));
    refreshedWith(List.of(new CompanyStorageFigures(1L, 990, 900, 3)));

    assertThat(storageSeries()).containsExactlyInAnyOrder(
        "workspace_storage_used_bytes{tenant=\"1\"} 990.0",
        "workspace_storage_quota_bytes{tenant=\"1\"} 900.0",
        "workspace_storage_users_near_limit{tenant=\"1\"} 3.0");
  }

  @Test
  @DisplayName("name the interval of the refresh in their help text")
  void nameTheIntervalInTheirHelpText() {
    refreshedWith(companies(1));

    List<String> helpTexts = new ArrayList<>();

    for (String line : registry.scrape().lines().toList()) {
      if (line.startsWith("# HELP " + STORAGE_SERIES)) {
        helpTexts.add(line);
      }
    }

    assertThat(helpTexts).hasSize(3).allMatch(helpText -> helpText.endsWith("refreshed every 60 s"));
  }

  @Test
  @DisplayName("name the company up to the declared count; above it one total stands alone, and back again")
  void nameTheCompanyUpToTheDeclaredCount() {
    refreshedWith(companies(LABELLED_COMPANIES));
    assertThat(storageSeries()).hasSize(3 * LABELLED_COMPANIES).allMatch(series -> series.contains("tenant="));

    refreshedWith(companies(LABELLED_COMPANIES + 1));
    assertThat(storageSeries()).containsExactlyInAnyOrder(
        "workspace_storage_used_bytes 1100.0",
        "workspace_storage_quota_bytes 11000.0",
        "workspace_storage_users_near_limit 22.0");

    refreshedWith(companies(LABELLED_COMPANIES));
    assertThat(storageSeries()).hasSize(3 * LABELLED_COMPANIES).allMatch(series -> series.contains("tenant="));
  }

  @ParameterizedTest(name = "from {0} companies to {1}")
  @CsvSource({"10, 11", "11, 10"})
  @DisplayName("never show the total beside the companies it adds up, not even while the count is crossed")
  void neverShowTheTotalBesideTheCompanies(int companiesBefore, int companiesAfter) {
    List<Set<Integer>> labelCountsAtEachAddition = new ArrayList<>();

    refreshedWith(companies(companiesBefore));
    registry.config().onMeterAdded(added -> labelCountsAtEachAddition.add(labelCountsWith(added)));
    refreshedWith(companies(companiesAfter));

    assertThat(labelCountsAtEachAddition).isNotEmpty().allSatisfy(labelCounts -> assertThat(labelCounts).hasSize(1));
  }

  @Test
  @DisplayName("keep the last figures when a refresh fails, which is logged and counted as a failure")
  void keepTheLastFiguresWhenARefreshFails() {
    refreshedWith(companies(1));
    List<String> seriesBefore = storageSeries();

    when(figures.figuresOfEveryCompany()).thenReturn(Mono.error(new QueryTimeoutException("canceled")));

    try (LogCapture log = LogCapture.open(StorageGaugeSchedule.class.getName(), Level.WARN)) {
      StepVerifier.create(schedule.refreshGauges()).verifyComplete();

      assertThat(log.events()).singleElement().satisfies(warning -> {
        assertThat(warning.getLevel()).isEqualTo(Level.WARN);
        assertThat(LogCapture.keyValueOf(warning, "error.type")).isEqualTo(QueryTimeoutException.class.getName());
        assertThat(LogCapture.keyValueOf(warning, "error.message")).contains("canceled");
      });
    }

    assertThat(storageSeries()).isEqualTo(seriesBefore);
    assertThat(refreshesWith("success")).isEqualTo(1);
    assertThat(refreshesWith("failure")).isEqualTo(1);
  }

  @Test
  @DisplayName("a refresh whose connection goes silent ends as a failure, is logged, and keeps the last figures")
  void aRefreshOnASilentConnectionEnds() {
    refreshedWith(companies(1));
    List<String> seriesBefore = storageSeries();

    when(figures.figuresOfEveryCompany()).thenReturn(Mono.never());

    try (LogCapture log = LogCapture.open(StorageGaugeSchedule.class.getName(), Level.WARN)) {
      StepVerifier.withVirtualTime(schedule::refreshGauges)
          .thenAwait(INTERVAL)
          .expectComplete()
          .verify(Duration.ofSeconds(5));

      assertThat(log.events()).singleElement().satisfies(warning ->
          assertThat(LogCapture.keyValueOf(warning, "error.type")).isEqualTo(TimeoutException.class.getName()));
    }

    assertThat(storageSeries()).isEqualTo(seriesBefore);
    assertThat(refreshesWith("success")).isEqualTo(1);
    assertThat(refreshesWith("failure")).isEqualTo(1);
  }

  @Test
  @DisplayName("name up to ten companies when only the interval is configured")
  void nameUpToTenCompaniesByDefault() {
    MapConfigurationPropertySource onlyTheInterval =
        new MapConfigurationPropertySource(Map.of("workspace.quota.gauges.interval", "60s"));

    StorageGaugeProperties properties = new Binder(onlyTheInterval)
        .bind("workspace.quota.gauges", StorageGaugeProperties.class)
        .get();

    assertThat(properties.labelledCompanies()).isEqualTo(10);
  }

  @Test
  void anIntervalOfNothingOrANegativeCountIsRefused() {
    assertThatThrownBy(() -> new StorageGaugeProperties(Duration.ZERO, LABELLED_COMPANIES))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.quota.gauges.interval");
    assertThatThrownBy(() -> new StorageGaugeProperties(INTERVAL, -1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.quota.gauges.labelled-companies");
    assertThat(new StorageGaugeProperties(INTERVAL, 0).labelledCompanies()).isZero();
  }

  private StorageGaugeSchedule scheduleWith(StorageGaugeProperties properties) {
    return new StorageGaugeSchedule(figures, new StorageGauges(registry, properties), registry);
  }

  private void refreshedWith(List<CompanyStorageFigures> figuresRead) {
    when(figures.figuresOfEveryCompany()).thenReturn(Mono.just(figuresRead));

    StepVerifier.create(schedule.refreshGauges()).verifyComplete();
  }

  private long refreshesWith(String outcome) {
    return registry.get("workspace.usage.refresh").tag("outcome", outcome).timer().count();
  }

  private static List<CompanyStorageFigures> companies(int count) {
    List<CompanyStorageFigures> companies = new ArrayList<>();

    for (long companyId = 1; companyId <= count; companyId++) {
      companies.add(new CompanyStorageFigures(companyId, 100, 1_000, 2));
    }

    return companies;
  }

  /** How many labels the series of one name carry. The registry tells of an addition before it holds the series. */
  private Set<Integer> labelCountsWith(Meter added) {
    Set<Integer> labelCounts = new HashSet<>();
    labelCounts.add(added.getId().getTags().size());

    for (Meter series : registry.find(added.getId().getName()).meters()) {
      labelCounts.add(series.getId().getTags().size());
    }

    return labelCounts;
  }

  private List<String> storageSeries() {
    return registry.scrape().lines().filter(line -> line.startsWith(STORAGE_SERIES)).toList();
  }
}

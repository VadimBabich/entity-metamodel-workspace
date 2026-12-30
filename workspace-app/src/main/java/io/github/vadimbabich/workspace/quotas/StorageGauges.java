package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.domain.CompanyStorageFigures;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.MultiGauge.Row;
import io.micrometer.core.instrument.Tags;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.springframework.stereotype.Component;

// Shows the figures of the last refresh. A scrape reads them from memory and never waits for the database.
@Component
class StorageGauges {

  private static final Tags ALL_COMPANIES = Tags.empty();

  private final MultiGauge usedBytes;
  private final MultiGauge quotaBytes;
  private final MultiGauge usersNearLimit;
  private final int labelledCompanies;

  // Micrometer reads the series from here at each scrape. The bean holds the map, so no collection takes it away.
  private volatile Map<Tags, Figures> figuresByLabel = Map.of();

  StorageGauges(MeterRegistry meters, StorageGaugeProperties properties) {
    String refreshed = ", refreshed every " + properties.interval().toSeconds() + " s";

    this.usedBytes = MultiGauge.builder("workspace.storage.used")
        .description("Bytes of the stored versions" + refreshed)
        .baseUnit("bytes")
        .register(meters);
    this.quotaBytes = MultiGauge.builder("workspace.storage.quota")
        .description("Bytes a company may store" + refreshed)
        .baseUnit("bytes")
        .register(meters);
    this.usersNearLimit = MultiGauge.builder("workspace.storage.users.near.limit")
        .description("Users with less than a tenth of their storage limit left" + refreshed)
        .register(meters);
    this.labelledCompanies = properties.labelledCompanies();
  }

  void show(List<CompanyStorageFigures> companies) {
    Map<Tags, Figures> newFigures = byLabel(companies);
    boolean showedTheTotal = figuresByLabel.containsKey(ALL_COMPANIES);
    boolean showsTheTotal = newFigures.containsKey(ALL_COMPANIES);

    // MultiGauge adds series before it removes old ones: a scrape in between would show a total beside its parts.
    if (showedTheTotal != showsTheTotal) {
      registerSeries(List.of());
    }

    figuresByLabel = newFigures;
    registerSeries(List.copyOf(newFigures.keySet()));
  }

  private Map<Tags, Figures> byLabel(List<CompanyStorageFigures> companies) {
    if (companies.size() > labelledCompanies) {
      return Map.of(ALL_COMPANIES, totalOf(companies));
    }

    Map<Tags, Figures> figuresOfEachCompany = new HashMap<>();

    for (CompanyStorageFigures company : companies) {
      Tags companyLabel = Tags.of("tenant", Long.toString(company.companyId()));
      figuresOfEachCompany.put(companyLabel, Figures.of(company));
    }

    return Map.copyOf(figuresOfEachCompany);
  }

  private static Figures totalOf(List<CompanyStorageFigures> companies) {
    Figures total = Figures.NOTHING;

    for (CompanyStorageFigures company : companies) {
      total = total.plus(Figures.of(company));
    }

    return total;
  }

  private void registerSeries(List<Tags> labels) {
    usedBytes.register(rowsOf(labels, Figures::usedBytes));
    quotaBytes.register(rowsOf(labels, Figures::quotaBytes));
    usersNearLimit.register(rowsOf(labels, Figures::usersNearLimit));
  }

  private List<Row<?>> rowsOf(List<Tags> labels, ToDoubleFunction<Figures> figure) {
    List<Row<?>> rows = new ArrayList<>();

    for (Tags label : labels) {
      rows.add(Row.of(label, this, gauges -> figure.applyAsDouble(gauges.shownFor(label))));
    }

    return rows;
  }

  private Figures shownFor(Tags label) {
    return figuresByLabel.getOrDefault(label, Figures.NOTHING);
  }

  // As a gauge exposes them. A sum of limits may pass the range of long, since a company's has no upper bound.
  private record Figures(double usedBytes, double quotaBytes, double usersNearLimit) {

    private static final Figures NOTHING = new Figures(0, 0, 0);

    private static Figures of(CompanyStorageFigures company) {
      return new Figures(company.usedBytes(), company.limitBytes(), company.usersNearLimit());
    }

    private Figures plus(Figures other) {
      return new Figures(
          usedBytes + other.usedBytes, quotaBytes + other.quotaBytes, usersNearLimit + other.usersNearLimit);
    }
  }
}

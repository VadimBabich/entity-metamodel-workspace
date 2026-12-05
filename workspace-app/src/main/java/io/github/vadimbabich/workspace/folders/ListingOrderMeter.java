package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.query.ListingOrder;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

// Every order costs an index on each write, so how often each is listed is what decides whether it keeps its index.
// The label takes the order's closed set of names, never anything the request supplies.
@Component
class ListingOrderMeter {

  private final Map<ListingOrder, Counter> listingsByOrder = new EnumMap<>(ListingOrder.class);

  ListingOrderMeter(MeterRegistry meters) {
    for (ListingOrder order : ListingOrder.values()) {
      Counter listings = Counter.builder("workspace.listings")
          .description("Listing pages served, by the order they were listed in")
          .tag("order", order.name().toLowerCase(Locale.ROOT))
          .register(meters);

      listingsByOrder.put(order, listings);
    }
  }

  void countListingIn(ListingOrder order) {
    listingsByOrder.get(order).increment();
  }
}

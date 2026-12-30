package io.github.vadimbabich.workspace.quotas;

import org.springframework.beans.factory.BeanFactory;
import reactor.core.publisher.Mono;

/** One run of the job that refreshes the storage gauges, for a test outside this package: no job runs by itself. */
public final class StorageGaugeRefresh {

  private StorageGaugeRefresh() {
  }

  public static Mono<Void> runIn(BeanFactory beans) {
    return beans.getBean(StorageGaugeSchedule.class).refreshGauges();
  }
}

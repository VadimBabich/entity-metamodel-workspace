package io.github.vadimbabich.workspace.config;

import reactor.core.publisher.Mono;

/** The settings of the caller a transaction begins for; empty when the transaction has no resolved caller. */
public interface CallerSettingsSource {

  Mono<CallerSettings> currentCaller();
}

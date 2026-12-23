package io.github.vadimbabich.workspace.identity;

import java.util.Optional;
import reactor.util.context.Context;
import reactor.util.context.ContextView;

/**
 * Who a transaction outside a request runs for: a scheduled job, or the user whose accepted work it finishes. It has
 * no role, so the access views grant it nothing.
 */
public record ActingParty(long companyId, String name) {

  private static final Class<ActingParty> CONTEXT_KEY = ActingParty.class;

  /** Transactions begun upstream of the {@code contextWrite} run for this party. */
  public Context actingIn(Context context) {
    return context.put(CONTEXT_KEY, this);
  }

  static Optional<ActingParty> foundIn(ContextView context) {
    return context.getOrEmpty(CONTEXT_KEY);
  }
}

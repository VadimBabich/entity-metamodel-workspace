package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingOrder;

record ListingQuery(long companyId, long appUserId, ListingScope scope, ListingOrder order, ListingFilters filters) {

  static ListingQuery of(Caller caller, ListingScope scope, ListingOrder order, ListingFilters filters) {
    return new ListingQuery(caller.companyId(), caller.appUserId(), scope, order, filters);
  }
}

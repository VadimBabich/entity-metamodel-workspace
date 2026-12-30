package io.github.vadimbabich.workspace.quotas;

import io.github.vadimbabich.workspace.contract.model.StorageState;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;

record StorageFigures(Allowance allowance, long trashedBytes) {

  // Compared as products, which stay exact and fit: a limit has at most 53 bits.
  StorageState state() {
    long limitBytes = allowance.limitBytes();
    long remainingBytes = allowance.remainingBytes();

    if (remainingBytes == 0) {
      return StorageState.EXCEEDED;
    }

    if (remainingBytes * 100 < limitBytes) {
      return StorageState.CRITICAL;
    }

    if (remainingBytes * 10 < limitBytes) {
      return StorageState.NEARING;
    }

    return StorageState.NORMAL;
  }
}

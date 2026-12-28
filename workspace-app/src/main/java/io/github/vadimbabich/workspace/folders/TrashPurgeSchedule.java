package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.domain.Operation;
import io.github.vadimbabich.workspace.domain.PurgeableItem;
import io.github.vadimbabich.workspace.identity.ActingParty;
import io.github.vadimbabich.workspace.operations.OperationService;
import io.r2dbc.postgresql.api.PostgresqlException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Every instance runs both jobs: a removal locks the item's row, so a second instance finds it gone and does nothing.
@Component
class TrashPurgeSchedule {

  static final String JOB_NAME = "system:trash-purge";

  private static final String ACCEPTED_PURGE_INTERVAL = "${" + TrashProperties.PREFIX + ".accepted-purge-interval:2s}";
  private static final String EXPIRY_INTERVAL = "${" + TrashProperties.PREFIX + ".expiry-interval:1h}";
  private static final String FIRST_EXPIRY_RUN_AFTER = "1m";

  private static final String DEADLOCK_DETECTED = "40P01";
  private static final String CONNECTION_FAILURE = "08006";
  private static final String CONNECTION_NOT_OPENED = "08003";
  private static final String SERVER_SHUTTING_DOWN = "57P01";
  private static final String SERVER_CRASHED = "57P02";
  private static final String SERVER_NOT_READY = "57P03";
  private static final Set<String> INTERRUPTIONS = Set.of(
      DEADLOCK_DETECTED, CONNECTION_FAILURE, CONNECTION_NOT_OPENED, SERVER_SHUTTING_DOWN, SERVER_CRASHED,
      SERVER_NOT_READY, BusyTags.LOCK_NOT_AVAILABLE);

  private static final Logger LOG = LoggerFactory.getLogger(TrashPurgeSchedule.class);

  private final TrashSweepService sweep;
  private final OperationService operations;
  private final TrashProperties properties;
  private final Clock clock;

  TrashPurgeSchedule(
      TrashSweepService sweep, OperationService operations, TrashProperties properties, Clock clock) {
    this.sweep = sweep;
    this.operations = operations;
    this.properties = properties;
    this.clock = clock;
  }

  @Scheduled(initialDelayString = ACCEPTED_PURGE_INTERVAL, fixedDelayString = ACCEPTED_PURGE_INTERVAL)
  Mono<Void> purgeAcceptedItems() {
    return operations.companiesWithPendingOperations()
        .flatMapIterable(companyIds -> companyIds)
        .concatMap(this::purgeAcceptedItemsOf)
        .then();
  }

  @Scheduled(initialDelayString = FIRST_EXPIRY_RUN_AFTER, fixedDelayString = EXPIRY_INTERVAL)
  Mono<Void> purgeExpiredItems() {
    return Mono.fromSupplier(this::expiryCutoff)
        .flatMap(this::purgeItemsTrashedBefore);
  }

  private Instant expiryCutoff() {
    return clock.instant().minus(properties.retention());
  }

  private Mono<Void> purgeItemsTrashedBefore(Instant trashedBefore) {
    return sweep.companiesHoldingTrashOlderThan(trashedBefore)
        .flatMapIterable(companyIds -> companyIds)
        .concatMap(companyId -> purgeExpiredItemsOf(companyId, trashedBefore))
        .then();
  }

  private Mono<Void> purgeAcceptedItemsOf(long companyId) {
    ActingParty job = new ActingParty(companyId, JOB_NAME);

    return operations.oldestPendingIn(companyId, properties.purgesPerRun())
        .contextWrite(job::actingIn)
        .flatMapIterable(pendingPurges -> pendingPurges)
        .concatMap(this::purgeAccepted)
        .then();
  }

  // Runs as the caller who asked, so the audit trail names them and not the job.
  private Mono<Void> purgeAccepted(Operation pendingPurge) {
    ActingParty requester = new ActingParty(pendingPurge.companyId(), pendingPurge.createdBy());

    return sweep.purgeAccepted(pendingPurge)
        .onErrorResume(TrashPurgeSchedule::isInterruption, failure -> leftPending(pendingPurge, failure))
        .onErrorResume(failure -> brokenDown(pendingPurge, failure))
        .contextWrite(requester::actingIn);
  }

  private static boolean isInterruption(Throwable failure) {
    Optional<PostgresqlException> databaseFailure = nearestDatabaseFailureBehind(failure);

    if (databaseFailure.isEmpty()) {
      return false;
    }

    String sqlState = databaseFailure.get().getErrorDetails().getCode();

    return INTERRUPTIONS.contains(sqlState);
  }

  private static Optional<PostgresqlException> nearestDatabaseFailureBehind(Throwable failure) {
    Throwable cause = failure.getCause();

    while (cause != null) {
      if (cause instanceof PostgresqlException databaseFailure) {
        return Optional.of(databaseFailure);
      }

      cause = cause.getCause();
    }

    return Optional.empty();
  }

  private static Mono<Void> leftPending(Operation pendingPurge, Throwable interruption) {
    acceptedPurgeLine(Level.WARN, pendingPurge, interruption)
        .log("An accepted purge was interrupted; it stays pending until the next run");

    return Mono.empty();
  }

  private Mono<Void> brokenDown(Operation pendingPurge, Throwable failure) {
    acceptedPurgeLine(Level.ERROR, pendingPurge, failure)
        .log("An accepted purge failed; its operation is marked failed and the item stays in the trash");

    return operations.brokeDown(pendingPurge);
  }

  private static LoggingEventBuilder acceptedPurgeLine(Level level, Operation pendingPurge, Throwable failure) {
    return LOG.atLevel(level)
        .addKeyValue("companyId", pendingPurge.companyId())
        .addKeyValue("operationId", pendingPurge.id())
        .addKeyValue("nodeId", pendingPurge.itemId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString);
  }

  private Mono<Void> purgeExpiredItemsOf(long companyId, Instant trashedBefore) {
    ActingParty job = new ActingParty(companyId, JOB_NAME);

    return sweep.longestTrashedIn(companyId, trashedBefore)
        .flatMapIterable(expiredItems -> expiredItems)
        .concatMap(expiredItem -> purgedOrLeft(expiredItem, trashedBefore))
        .then()
        .contextWrite(job::actingIn);
  }

  private Mono<Boolean> purgedOrLeft(PurgeableItem expiredItem, Instant trashedBefore) {
    return sweep.purgeExpired(expiredItem, trashedBefore)
        .onErrorResume(TrashPurgeSchedule::isInterruption, failure -> leftForTheNextRun(expiredItem, failure))
        .onErrorResume(failure -> leftInTheTrash(expiredItem, failure));
  }

  private static Mono<Boolean> leftForTheNextRun(PurgeableItem expiredItem, Throwable interruption) {
    expiredItemLine(Level.WARN, expiredItem, interruption)
        .log("The purge of an expired item was interrupted; it stays in the trash until the next run");

    return Mono.just(false);
  }

  private static Mono<Boolean> leftInTheTrash(PurgeableItem expiredItem, Throwable failure) {
    expiredItemLine(Level.ERROR, expiredItem, failure)
        .log("An expired item could not be purged; it stays in the trash until the next run");

    return Mono.just(false);
  }

  private static LoggingEventBuilder expiredItemLine(Level level, PurgeableItem expiredItem, Throwable failure) {
    return LOG.atLevel(level)
        .addKeyValue("companyId", expiredItem.companyId())
        .addKeyValue("nodeId", expiredItem.nodeId())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString);
  }
}

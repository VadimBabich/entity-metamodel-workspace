package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.SortOrder;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;
import io.github.vadimbabich.workspace.audit.AuditQuery.Position;
import io.github.vadimbabich.workspace.audit.AuditQuery.TransactionPosition;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import io.github.vadimbabich.workspace.domain.AuditRecord;
import io.github.vadimbabich.workspace.domain.AuditRecord__;
import io.github.vadimbabich.workspace.query.ActorConditions;
import io.github.vadimbabich.workspace.query.ActorName;
import io.github.vadimbabich.workspace.query.AuditConditions;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

interface AuditRecordRepository extends Repository<AuditRecord, Long>, AuditRecordQueries {
}

interface AuditRecordQueries {

  Mono<Slice<ListedRecord>> newestFirst(AuditQuery query, int limit);

  Mono<Slice<ListedRecord>> newestFirstAfter(AuditQuery query, Position lastRead, int limit);

  /** Ends before the first record that an open transaction could still get ahead of. */
  Mono<Slice<ListedRecord>> byTransactionAfter(AuditQuery query, TransactionPosition lastRead, int limit);

  /** What the user did and what others changed about them, never a refusal. */
  Mono<Slice<ListedRecord>> ownNewestFirst(OwnAuditQuery query, int limit);

  Mono<Slice<ListedRecord>> ownNewestFirstAfter(OwnAuditQuery query, Position lastRead, int limit);
}

@Component
class AuditRecordQueriesImpl implements AuditRecordQueries {

  private static final Logger LOG = LoggerFactory.getLogger(AuditRecordQueriesImpl.class);
  private static final EntityRef<AppUser> KNOWN_ACTOR = AppUser__.ENTITY.as("known_actor");
  private static final EntityRef<AppUser> KNOWN_AFFECTED_USER = AppUser__.ENTITY.as("known_affected_user");
  private static final SortOrder[] NEWEST_FIRST = {AuditRecord__.RECORDED_AT.desc(), AuditRecord__.ID.desc()};
  private static final SortOrder[] LOWEST_TRANSACTION_FIRST =
      {AuditRecord__.TRANSACTION_NUMBER.asc(), AuditRecord__.ID.asc()};
  private static final Comparator<ListedRecord> OLDEST_RECORD_FIRST =
      Comparator.comparing(AuditRecordQueriesImpl::timeOf).thenComparing(AuditRecordQueriesImpl::idOf);
  private static final String REFUSED = "refused";
  private static final String SUCCEEDED = "succeeded";

  // Ids start at 1.
  private static final long ID_OF_NO_ITEM = 0;

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  AuditRecordQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  @Override
  public Mono<Slice<ListedRecord>> newestFirst(AuditQuery query, int limit) {
    Condition matchingUntilNow = matching(query).and(AuditConditions.isNotInTheFuture());

    return pageOf("newestFirst", query.companyId(), matchingUntilNow, NEWEST_FIRST, limit);
  }

  @Override
  public Mono<Slice<ListedRecord>> newestFirstAfter(AuditQuery query, Position lastRead, int limit) {
    Condition afterTheLastRead = AuditConditions.isBefore(lastRead.recordedAt(), lastRead.recordId());

    return pageOf("newestFirstAfter", query.companyId(), matching(query).and(afterTheLastRead), NEWEST_FIRST, limit);
  }

  // Without isNotInTheFuture, although it would spare the months created ahead: a record whose transaction began
  // after this one can have a lower number than a listed one, and leaving it out would lose it for good.
  @Override
  public Mono<Slice<ListedRecord>> byTransactionAfter(AuditQuery query, TransactionPosition lastRead, int limit) {
    Condition afterTheLastRead = AuditConditions.isAfter(lastRead.transactionNumber(), lastRead.recordId());
    Condition readableNow = afterTheLastRead.and(AuditConditions.isBelowTheOldestOpenTransaction());

    return pageOf(
        "byTransactionAfter", query.companyId(), matching(query).and(readableNow), LOWEST_TRANSACTION_FIRST, limit);
  }

  @Override
  public Mono<Slice<ListedRecord>> ownNewestFirst(OwnAuditQuery query, int limit) {
    return ownPageOf("ownNewestFirst", query, AuditConditions.isNotInTheFuture(), limit);
  }

  @Override
  public Mono<Slice<ListedRecord>> ownNewestFirstAfter(OwnAuditQuery query, Position lastRead, int limit) {
    Condition afterTheLastRead = AuditConditions.isBefore(lastRead.recordedAt(), lastRead.recordId());

    return ownPageOf("ownNewestFirstAfter", query, afterTheLastRead, limit);
  }

  // Two reads, deliberately: one with an "or" could take neither index in the order of the page and would sort all
  // records of the user.
  private Mono<Slice<ListedRecord>> ownPageOf(
      String queryName, OwnAuditQuery query, Condition placeOfThePage, int limit) {
    Condition succeeded = matching(query.companyId(), query.filters())
        .and(hasTheOutcome(SUCCEEDED))
        .and(placeOfThePage);
    Condition doneByTheUser = succeeded.and(AuditRecord__.ACTOR.is(query.subject()));
    Condition changedAboutTheUser = succeeded.and(AuditConditions.isAChangeByAnotherOf(query.subject()));

    return Flux.concat(
            pageOf(queryName, query.companyId(), doneByTheUser, NEWEST_FIRST, limit),
            pageOf(queryName, query.companyId(), changedAboutTheUser, NEWEST_FIRST, limit))
        .collectList()
        .map(pagesOfBothKinds -> newestOf(pagesOfBothKinds, limit));
  }

  private static Slice<ListedRecord> newestOf(List<Slice<ListedRecord>> pages, int limit) {
    List<ListedRecord> newestFirst = new ArrayList<>();
    boolean moreStored = false;

    for (Slice<ListedRecord> page : pages) {
      newestFirst.addAll(page.getContent());
      moreStored = moreStored || page.hasNext();
    }

    newestFirst.sort(OLDEST_RECORD_FIRST.reversed());

    if (newestFirst.size() > limit) {
      return new SliceImpl<>(List.copyOf(newestFirst.subList(0, limit)), PageRequest.of(0, limit), true);
    }

    return new SliceImpl<>(List.copyOf(newestFirst), PageRequest.of(0, limit), moreStored);
  }

  private static Instant timeOf(ListedRecord listedRecord) {
    return listedRecord.auditRecord().recordedAt();
  }

  private static long idOf(ListedRecord listedRecord) {
    return Objects.requireNonNull(listedRecord.auditRecord().id());
  }

  // A slice asks for one row more than the page holds.
  private Mono<Slice<ListedRecord>> pageOf(
      String queryName, long companyId, Condition listed, SortOrder[] order, int limit) {
    FluentSelect<AuditRecord> recordsWithNames = FluentSelect.from(AuditRecord__.ENTITY)
        .leftOuterJoin(KNOWN_ACTOR)
        .on(ActorConditions.isTheUser(KNOWN_ACTOR, AuditRecord__.ACTOR, AuditRecord__.COMPANY_ID))
        .leftOuterJoin(KNOWN_AFFECTED_USER)
        .on(ActorConditions.isTheUser(KNOWN_AFFECTED_USER, AuditRecord__.AFFECTED_SUBJECT, AuditRecord__.COMPANY_ID))
        .alsoSelect(KNOWN_ACTOR)
        .alsoSelect(KNOWN_AFFECTED_USER)
        .where(listed)
        .orderBy(order);

    LOG.atDebug()
        .addKeyValue("queryName", queryName)
        .addKeyValue("companyId", companyId)
        .addKeyValue("sqlPreview", () -> renderer.render(recordsWithNames).preview())
        .log("query");

    return executor.slice(recordsWithNames, PageRequest.of(0, limit), AuditRecordQueriesImpl::listedRecordOf);
  }

  private static Condition matching(AuditQuery query) {
    return matching(query.companyId(), query.filters());
  }

  private static Condition matching(long companyId, Filters filters) {
    Condition matching = AuditRecord__.COMPANY_ID.is(companyId);

    for (Condition filterCondition : conditionsOf(filters)) {
      matching = matching.and(filterCondition);
    }

    return matching;
  }

  private static List<Condition> conditionsOf(Filters filters) {
    List<Condition> conditions = new ArrayList<>();

    String itemId = filters.itemId();
    if (itemId != null) {
      conditions.add(AuditRecord__.ITEM_ID.is(WireIdentifiers.storedIdIn(itemId).orElse(ID_OF_NO_ITEM)));
    }

    String actor = filters.actor();
    if (actor != null) {
      conditions.add(AuditRecord__.ACTOR.is(actor));
    }

    String subject = filters.subject();
    if (subject != null) {
      conditions.add(AuditRecord__.SUBJECT.is(subject));
    }

    String action = filters.action();
    if (action != null) {
      conditions.add(AuditRecord__.ACTION.is(action));
    }

    String outcome = filters.outcome();
    if (outcome != null) {
      conditions.add(hasTheOutcome(outcome));
    }

    conditions.addAll(periodConditions(filters));

    return conditions;
  }

  private static Condition hasTheOutcome(String outcome) {
    if (REFUSED.equals(outcome)) {
      return AuditConditions.isRefused();
    }

    return AuditRecord__.OUTCOME.is(outcome);
  }

  private static List<Condition> periodConditions(Filters filters) {
    List<Condition> conditions = new ArrayList<>();

    Instant recordedFrom = filters.recordedFrom();
    if (recordedFrom != null) {
      conditions.add(AuditRecord__.RECORDED_AT.gte(recordedFrom));
    }

    Instant recordedBefore = filters.recordedBefore();
    if (recordedBefore != null) {
      conditions.add(AuditRecord__.RECORDED_AT.lt(recordedBefore));
    }

    return conditions;
  }

  private static ListedRecord listedRecordOf(ProjectedRow row) {
    AuditRecord auditRecord = row.read(AuditRecord__.ENTITY);
    Optional<ActorName> actorName = row.readProjectionOptional(KNOWN_ACTOR, ActorName.class);
    Optional<ActorName> affectedUserName = row.readProjectionOptional(KNOWN_AFFECTED_USER, ActorName.class);

    return new ListedRecord(auditRecord, actorName, affectedUserName);
  }
}

package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.FluentSelect;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.MetamodelQueryExecutor;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.ProjectedRow;
import io.github.vadimbabich.entitymetamodel.runtime.r2dbc.QueryRenderer;
import io.github.vadimbabich.workspace.domain.AccessPolicy;
import io.github.vadimbabich.workspace.domain.AccessPolicy__;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.data.relational.core.query.Criteria;
import org.springframework.data.relational.core.query.Query;
import org.springframework.data.relational.core.query.Update;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface AccessPolicyRepository extends Repository<AccessPolicy, Long>, AccessPolicyQueries, AccessPolicyUpdates {
}

interface AccessPolicyQueries {

  Mono<List<SetPolicy>> policiesSetOn(long companyId, long nodeId);
}

@Component
class AccessPolicyQueriesImpl implements AccessPolicyQueries {

  private static final Logger LOG = LoggerFactory.getLogger(AccessPolicyQueriesImpl.class);
  private static final EntityRef<AppUser> SETTER = AppUser__.ENTITY.as("setter");

  private final MetamodelQueryExecutor executor;
  private final QueryRenderer renderer;

  AccessPolicyQueriesImpl(MetamodelQueryExecutor executor, QueryRenderer renderer) {
    this.executor = executor;
    this.renderer = renderer;
  }

  // No limit: a replacement must see every policy of the item, and the API admits a bounded number of them.
  @Override
  public Mono<List<SetPolicy>> policiesSetOn(long companyId, long nodeId) {
    Condition onTheItem = AccessPolicy__.COMPANY_ID.is(companyId)
        .and(AccessPolicy__.NODE_ID.is(nodeId));
    FluentSelect<AccessPolicy> oldestFirstWithSetters = FluentSelect.from(AccessPolicy__.ENTITY)
        .leftOuterJoin(SETTER).on(isTheSetter())
        .alsoSelect(SETTER)
        .where(onTheItem)
        .orderBy(AccessPolicy__.ID.asc());

    LOG.atDebug()
        .addKeyValue("queryName", "policiesSetOn")
        .addKeyValue("nodeId", nodeId)
        .addKeyValue("sqlPreview", () -> renderer.render(oldestFirstWithSetters).preview())
        .log("query");

    return executor.list(oldestFirstWithSetters, AccessPolicyQueriesImpl::setPolicyOf);
  }

  private static Condition isTheSetter() {
    Condition sameSubject = AppUser__.SUB.of(SETTER).eq(AccessPolicy__.GIVEN_BY);
    Condition sameCompany = AppUser__.COMPANY_ID.of(SETTER).eq(AccessPolicy__.COMPANY_ID);

    return sameSubject.and(sameCompany);
  }

  private static SetPolicy setPolicyOf(ProjectedRow row) {
    AccessPolicy policy = row.read(AccessPolicy__.ENTITY);
    Optional<ActorName> setter = row.readProjectionOptional(SETTER, ActorName.class);

    return new SetPolicy(policy, setter);
  }
}

interface AccessPolicyUpdates {

  Mono<Void> set(AccessPolicy newPolicy);

  Mono<Void> setLevel(long companyId, long policyId, short level, String setter);

  Mono<Void> remove(long companyId, long policyId);
}

@Component
class AccessPolicyUpdatesImpl implements AccessPolicyUpdates {

  private final R2dbcEntityTemplate entityTemplate;

  AccessPolicyUpdatesImpl(R2dbcEntityTemplate entityTemplate) {
    this.entityTemplate = entityTemplate;
  }

  @Override
  public Mono<Void> set(AccessPolicy newPolicy) {
    return entityTemplate.insert(newPolicy)
        .then();
  }

  // A trigger sets the time of the change.
  @Override
  public Mono<Void> setLevel(long companyId, long policyId, short level, String setter) {
    Update newLevel = Update.update(AccessPolicy__.LEVEL.name(), level)
        .set(AccessPolicy__.GIVEN_BY.name(), setter);

    return entityTemplate.update(Query.query(policyOf(companyId, policyId)), newLevel, AccessPolicy.class)
        .then();
  }

  @Override
  public Mono<Void> remove(long companyId, long policyId) {
    return entityTemplate.delete(Query.query(policyOf(companyId, policyId)), AccessPolicy.class)
        .then();
  }

  private static Criteria policyOf(long companyId, long policyId) {
    return Criteria.where(AccessPolicy__.COMPANY_ID.name()).is(companyId)
        .and(AccessPolicy__.ID.name()).is(policyId);
  }
}

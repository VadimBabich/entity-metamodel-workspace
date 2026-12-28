package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.PropertyRef;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.AppUser__;

/** Join conditions between a row and the users whose subjects it stores. */
public final class ActorConditions {

  private ActorConditions() {
  }

  /** Names the company as well: on the subject alone the row would show the name of another company's user. */
  public static <T> Condition isTheUser(EntityRef<AppUser> user, PropertyRef<T, String> actor,
      PropertyRef<T, Long> companyId) {
    Condition sameSubject = AppUser__.SUB.of(user).eq(actor);
    Condition sameCompany = AppUser__.COMPANY_ID.of(user).eq(companyId);

    return sameSubject.and(sameCompany);
  }
}

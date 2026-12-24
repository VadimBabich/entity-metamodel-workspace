package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.directory.AppUserRepository;
import io.github.vadimbabich.workspace.directory.CompanyRepository;
import io.github.vadimbabich.workspace.directory.InactiveUserRepository;
import io.github.vadimbabich.workspace.directory.UserProfile;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.Company;
import java.time.Clock;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
class CallerResolver {

  private final CompanyRepository companies;
  private final AppUserRepository users;
  private final InactiveUserRepository inactiveUsers;
  private final Clock clock;

  CallerResolver(
      CompanyRepository companies, AppUserRepository users, InactiveUserRepository inactiveUsers, Clock clock) {
    this.companies = companies;
    this.users = users;
    this.inactiveUsers = inactiveUsers;
    this.clock = clock;
  }

  Mono<Caller> resolve(Jwt token) {
    return Mono.fromCallable(() -> TokenIdentity.from(token))
        .flatMap(this::callerFor);
  }

  private Mono<Caller> callerFor(TokenIdentity identity) {
    return companies.withAlias(identity.companyAlias())
        .switchIfEmpty(Mono.error(() -> new CallerRefusedException("the token names an unknown organization")))
        .flatMap(company -> callerInCompany(identity, company));
  }

  private Mono<Caller> callerInCompany(TokenIdentity identity, Company company) {
    long tokenCompanyId = Objects.requireNonNull(company.id());

    return refusedIfInactiveIn(tokenCompanyId, identity)
        .then(Mono.defer(() -> userRowOf(identity, tokenCompanyId)))
        .switchIfEmpty(Mono.error(() -> new CallerRefusedException("the caller's user row could not be read")))
        .map(user -> callerOf(user, tokenCompanyId));
  }

  private static Caller callerOf(AppUser user, long tokenCompanyId) {
    long appUserId = Objects.requireNonNull(user.id());

    return new Caller(tokenCompanyId, appUserId, user.sub());
  }

  private Mono<AppUser> userRowOf(TokenIdentity identity, long tokenCompanyId) {
    return users.withSub(identity.sub())
        .flatMap(existingUser -> synchronised(existingUser, identity, tokenCompanyId))
        .switchIfEmpty(Mono.defer(() -> insertedUser(identity, tokenCompanyId)));
  }

  private Mono<Void> refusedIfInactiveIn(long tokenCompanyId, TokenIdentity identity) {
    return inactiveUsers.isMarked(tokenCompanyId, identity.sub())
        .filter(marked -> marked)
        .flatMap(_ -> Mono.error(new CallerRefusedException("the user is disabled")));
  }

  private Mono<AppUser> insertedUser(TokenIdentity identity, long tokenCompanyId) {
    UserProfile profile = identity.profile();
    AppUser newUser = new AppUser(
        null,
        tokenCompanyId,
        identity.sub(),
        profile.username(),
        profile.email(),
        profile.emailVerified(),
        profile.displayName(),
        null);

    return users.save(newUser)
        .onErrorResume(DuplicateKeyException.class, _ -> users.withSub(identity.sub()));
  }

  private Mono<AppUser> synchronised(AppUser existingUser, TokenIdentity identity, long tokenCompanyId) {
    boolean movedToAnotherCompany = existingUser.companyId() != tokenCompanyId;

    if (movedToAnotherCompany) {
      return movedToTokenCompany(existingUser, identity, tokenCompanyId);
    }

    boolean profileChanged = !identity.profile().equals(UserProfile.of(existingUser));

    if (profileChanged) {
      return profileRefreshed(existingUser, identity);
    }

    return Mono.just(existingUser);
  }

  private Mono<AppUser> profileRefreshed(AppUser existingUser, TokenIdentity identity) {
    long appUserId = Objects.requireNonNull(existingUser.id());

    return users.refreshProfile(appUserId, identity.profile(), clock.instant())
        .then(reread(existingUser));
  }

  private Mono<AppUser> movedToTokenCompany(AppUser existingUser, TokenIdentity identity, long tokenCompanyId) {
    long appUserId = Objects.requireNonNull(existingUser.id());

    return users.moveToCompany(appUserId, tokenCompanyId, identity.profile(), clock.instant())
        .then(reread(existingUser));
  }

  private Mono<AppUser> reread(AppUser existingUser) {
    return Mono.defer(() -> users.withSub(existingUser.sub()));
  }
}

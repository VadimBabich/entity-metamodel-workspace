package io.github.vadimbabich.workspace.identity;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.workspace.directory.AppUserRepository;
import io.github.vadimbabich.workspace.directory.CompanyRepository;
import io.github.vadimbabich.workspace.directory.InactiveUserRepository;
import io.github.vadimbabich.workspace.domain.AppUser;
import io.github.vadimbabich.workspace.domain.Company;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class CallerResolverTest {

  private static final long ACME = 1;
  private static final long GLOBEX = 2;
  private static final String SUB = "sub-alice";

  private final CompanyRepository companies = mock(CompanyRepository.class);
  private final AppUserRepository users = mock(AppUserRepository.class);
  private final InactiveUserRepository inactiveUsers = mock(InactiveUserRepository.class);
  private final CallerResolver callers = new CallerResolver(companies, users, inactiveUsers, Clock.systemUTC());

  @BeforeEach
  void nobodyIsMarkedInactive() {
    when(inactiveUsers.isMarked(anyLong(), any())).thenReturn(Mono.just(false));
  }

  @Test
  void aUserWhoseTokenNamesAnotherCompanyIsMovedThereAndCalledFromIt() {
    when(companies.withAlias("globex")).thenReturn(Mono.just(new Company(GLOBEX, "globex", "Globex")));
    when(users.withSub(SUB)).thenReturn(Mono.just(aliceInAcme()));
    when(users.moveToCompany(anyLong(), eq(GLOBEX), any(), any())).thenReturn(Mono.empty());

    StepVerifier.create(callers.resolve(globexToken()))
        .expectNextMatches(caller -> caller.companyId() == GLOBEX)
        .verifyComplete();

    verify(users).moveToCompany(eq(7L), eq(GLOBEX), any(), any());
  }

  @Test
  void aLostInsertRaceWhoseRereadFindsNothingIsRefused() {
    when(companies.withAlias("globex")).thenReturn(Mono.just(new Company(GLOBEX, "globex", "Globex")));
    when(users.withSub(SUB)).thenReturn(Mono.empty());
    when(users.save(any())).thenReturn(Mono.error(new DuplicateKeyException("app_user_sub_key")));

    StepVerifier.create(callers.resolve(globexToken()))
        .expectError(CallerRefusedException.class)
        .verify();
  }

  private static AppUser aliceInAcme() {
    return new AppUser(7L, ACME, SUB, SUB, null, false, null, Instant.EPOCH);
  }

  private static Jwt globexToken() {
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject(SUB)
        .claim("organization", List.of("globex"))
        .build();
  }
}

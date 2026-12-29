package io.github.vadimbabich.workspace.identity;

import static io.github.vadimbabich.workspace.support.TestCallers.organizationClaimFor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vadimbabich.workspace.directory.AppUserRepository;
import io.github.vadimbabich.workspace.directory.CompanyRepository;
import io.github.vadimbabich.workspace.directory.InactiveUserRepository;
import io.github.vadimbabich.workspace.domain.Company;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class CallerResolverTest {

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
  void aLostInsertRaceWhoseRereadFindsNothingIsRefused() {
    when(companies.withAlias("globex")).thenReturn(Mono.just(new Company(GLOBEX, "globex", "Globex")));
    when(users.withSub(GLOBEX, SUB)).thenReturn(Mono.empty());
    when(users.save(any())).thenReturn(Mono.error(new DuplicateKeyException("app_user_company_id_sub_key")));

    StepVerifier.create(callers.resolve(globexToken()))
        .expectError(CallerRefusedException.class)
        .verify();
  }

  private static Jwt globexToken() {
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .subject(SUB)
        .claim("organization", organizationClaimFor("globex"))
        .build();
  }
}

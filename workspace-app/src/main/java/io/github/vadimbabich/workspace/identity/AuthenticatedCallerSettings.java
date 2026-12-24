package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.config.CallerSettingsSource;
import java.util.Map;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;
import tools.jackson.databind.json.JsonMapper;

// An authentication without a resolved caller gets no settings, so the access views show nothing. It always comes
// before an acting party, so a request cannot pose as one.
@Component
class AuthenticatedCallerSettings implements CallerSettingsSource {

  private static final String SUB = "sub";

  private final JsonMapper json;
  private final String standInRole;

  AuthenticatedCallerSettings(JsonMapper json, StandInProperties standIn) {
    this.json = json;
    this.standInRole = standIn.role();
  }

  @Override
  public Mono<CallerSettings> currentCaller() {
    return CallerAuthentication.current()
        .map(this::settingsOf)
        .switchIfEmpty(Mono.deferContextual(this::settingsOfTheActingParty));
  }

  private Mono<CallerSettings> settingsOfTheActingParty(ContextView context) {
    return Mono.justOrEmpty(ActingParty.foundIn(context))
        .map(this::settingsOf);
  }

  private CallerSettings settingsOf(ActingParty actingParty) {
    String attributesJson = json.writeValueAsString(Map.of(SUB, actingParty.name()));

    return new CallerSettings(actingParty.name(), actingParty.companyId(), attributesJson, ApiRole.NO_ROLE, false);
  }

  private CallerSettings settingsOf(CallerAuthentication callerAuthentication) {
    Caller caller = callerAuthentication.getPrincipal();
    String attributesJson = json.writeValueAsString(Map.of(SUB, caller.sub()));
    int roleLevel = ApiRole.highestLevelAmong(callerAuthentication.getAuthorities());
    boolean standsIn = holdsTheStandInRole(callerAuthentication);

    return new CallerSettings(caller.sub(), caller.companyId(), attributesJson, roleLevel, standsIn);
  }

  private boolean holdsTheStandInRole(CallerAuthentication callerAuthentication) {
    for (GrantedAuthority authority : callerAuthentication.getAuthorities()) {
      if (standInRole.equals(authority.getAuthority())) {
        return true;
      }
    }

    return false;
  }
}

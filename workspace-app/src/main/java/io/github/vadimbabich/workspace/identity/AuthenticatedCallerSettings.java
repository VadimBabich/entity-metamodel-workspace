package io.github.vadimbabich.workspace.identity;

import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.config.CallerSettingsSource;
import java.util.Map;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

// Any authentication but a caller CallerFilter resolved gets no settings, so the access views show nothing. The
// attributes are the published ones, today only sub.
@Component
class AuthenticatedCallerSettings implements CallerSettingsSource {

  private static final String SUB = "sub";

  private final JsonMapper json;

  AuthenticatedCallerSettings(JsonMapper json) {
    this.json = json;
  }

  @Override
  public Mono<CallerSettings> currentCaller() {
    return CallerAuthentication.current()
        .map(this::settingsOf);
  }

  private CallerSettings settingsOf(CallerAuthentication callerAuthentication) {
    Caller caller = callerAuthentication.getPrincipal();
    String attributesJson = json.writeValueAsString(Map.of(SUB, caller.sub()));
    int roleLevel = ApiRole.highestLevelAmong(callerAuthentication.getAuthorities());

    return new CallerSettings(caller.sub(), caller.companyId(), attributesJson, roleLevel);
  }
}

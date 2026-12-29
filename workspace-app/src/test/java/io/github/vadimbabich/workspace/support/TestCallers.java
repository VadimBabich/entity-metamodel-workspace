package io.github.vadimbabich.workspace.support;

import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.JwtMutator;

public final class TestCallers {

  public static final String ACME = "acme";
  public static final String GLOBEX = "globex";
  public static final String DEFAULT_SUBJECT = "sub-default-caller";
  public static final String ALICE = "sub-alice";
  public static final String HEIDI = "sub-heidi";
  public static final String ADMINISTRATOR = "sub-administrator";
  public static final List<String> API_ROLES = List.of("list", "read", "write", "delete", "assign");
  public static final String ADMINISTRATOR_ROLE = "company-admin";
  public static final String STAND_IN_ROLE = "stand-in";

  private TestCallers() {
  }

  public static JwtMutator acmeMember() {
    return memberOf(ACME, DEFAULT_SUBJECT);
  }

  public static JwtMutator alice() {
    return memberOf(ACME, ALICE);
  }

  public static JwtMutator heidi() {
    return memberOf(ACME, HEIDI);
  }

  public static JwtMutator acmeAdministrator() {
    return holdingOnly(memberOf(ACME, ADMINISTRATOR), ADMINISTRATOR_ROLE);
  }

  public static String attributesOf(String subject) {
    return "{\"sub\": \"%s\"}".formatted(subject);
  }

  public static Map<String, Object> organizationClaimFor(String companyAlias) {
    return Map.of(companyAlias, Map.of());
  }

  public static JwtMutator memberOf(String companyAlias, String subject) {
    return withOrganizationClaim(subject, organizationClaimFor(companyAlias));
  }

  public static JwtMutator namedMemberOf(String companyAlias, String subject, String displayName) {
    return mockJwt()
        .jwt(token -> token.subject(subject)
            .claim("organization", organizationClaimFor(companyAlias))
            .claim(StandardClaimNames.NAME, displayName))
        .authorities(authoritiesOf(API_ROLES));
  }

  public static JwtMutator withOrganizationClaim(String subject, Object organizationClaim) {
    return mockJwt()
        .jwt(token -> token.subject(subject).claim("organization", organizationClaim))
        .authorities(authoritiesOf(API_ROLES));
  }

  public static JwtMutator withoutOrganization(String subject) {
    return mockJwt()
        .jwt(token -> token.subject(subject))
        .authorities(authoritiesOf(API_ROLES));
  }

  public static JwtMutator holdingOnly(JwtMutator caller, String... roles) {
    return caller.authorities(authoritiesOf(List.of(roles)));
  }

  public static JwtMutator standingIn(JwtMutator caller) {
    List<String> rolesWithTheStandIns = new ArrayList<>(API_ROLES);
    rolesWithTheStandIns.add(STAND_IN_ROLE);

    return caller.authorities(authoritiesOf(rolesWithTheStandIns));
  }

  public static JwtMutator holdingNoRole(JwtMutator caller) {
    return caller.authorities(List.of());
  }

  private static List<GrantedAuthority> authoritiesOf(List<String> roles) {
    List<GrantedAuthority> authorities = new ArrayList<>();

    for (String role : roles) {
      authorities.add(new SimpleGrantedAuthority(role));
    }

    return List.copyOf(authorities);
  }
}

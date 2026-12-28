package io.github.vadimbabich.workspace.access;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.access.ReferenceAccess.Caller;
import io.github.vadimbabich.workspace.access.ReferenceAccess.Permission;
import io.github.vadimbabich.workspace.config.CallerSettings;
import io.github.vadimbabich.workspace.support.CallerDatabase;
import io.github.vadimbabich.workspace.support.FixtureDatabase;
import io.github.vadimbabich.workspace.support.WorkspaceIntegrationTest;
import io.r2dbc.spi.Readable;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

@WorkspaceIntegrationTest
@DisplayName("Access definition")
class AccessDefinitionIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ALL_PERMISSIONS = """
      select node_id, visible, can_list, can_read, can_write, can_delete, can_assign from acl.node_permission
      """;
  private static final int ROLE_DELETE = 4;
  private static final int ROLE_ASSIGN = 5;
  private static final int SEEDS_PER_SHAPE = 3;
  private static final int READS_AT_ONCE = 8;
  private static final Permission HIDDEN = Permission.of(0, false, false);

  @Autowired
  FixtureDatabase fixtures;

  @Autowired
  CallerDatabase callers;

  @BeforeEach
  void startEmpty() {
    fixtures.deleteAllRows().block();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("ownersScenarios")
  @DisplayName("the owner's scenarios: a restriction never grants, and never lowers an owner")
  void theOwnersScenariosGiveTheRuledLevel(String description, Scenario scenario) {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    company.addPolicy(company.root(), Map.of(), 4);
    AccessTree.Item parentOfTheFolder = company.root();

    if (scenario.boundAbove()) {
      parentOfTheFolder = company.addFolder(company.root(), "h");
      company.addPolicy(parentOfTheFolder, Map.of(), 0);
    }

    AccessTree.Item folder = company.addFolder(parentOfTheFolder, "u1");
    AccessTree.Item file = company.addFile(folder, "u2");

    ScenarioPolicy folderPolicy = scenario.policyOnTheFolder();
    if (folderPolicy != null) {
      company.addPolicy(folder, folderPolicy.subjects(), folderPolicy.level());
    }

    ScenarioPolicy filePolicy = scenario.policyOnTheFile();
    if (filePolicy != null) {
      company.addPolicy(file, filePolicy.subjects(), filePolicy.level());
    }

    Permission seen = permissionsOf(company, caller(scenario.caller(), ROLE_DELETE)).get(file.id());

    assertThat(dataLevelOf(seen)).isEqualTo(scenario.expectedLevel());
  }

  static Stream<Arguments> ownersScenarios() {
    ScenarioPolicy salesMayRead = new ScenarioPolicy(Map.of("department", "sales"), 2);
    ScenarioPolicy everyoneNothing = new ScenarioPolicy(Map.of(), 0);
    ScenarioPolicy namesU1AtDelete = new ScenarioPolicy(Map.of("sub", "u1"), 4);

    return Stream.of(
        Arguments.of("G: u1 bound above, nothing else", new Scenario(true, null, null, "u1", 0)),
        Arguments.of("H: someone narrows the file in u1's folder", new Scenario(true, null, salesMayRead, "u1", 0)),
        Arguments.of("I2: someone narrows u1's own folder", new Scenario(true, salesMayRead, null, "u1", 0)),
        Arguments.of("I3: someone puts everyone-none on u1's own folder",
            new Scenario(true, everyoneNothing, null, "u1", 0)),
        Arguments.of("I4: a policy on u1's folder names u1 at delete",
            new Scenario(true, namesU1AtDelete, null, "u1", 4)),
        Arguments.of("K: nothing binds above; someone narrows the file",
            new Scenario(false, null, salesMayRead, "u1", 4)),
        Arguments.of("R: u2 bound above; everyone-none on u2's own file",
            new Scenario(true, null, everyoneNothing, "u2", 1)));
  }

  @Test
  void withNoPolicyInTheCompanyOnlyOwnersSeeTheirItems() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    AccessTree.Item ownersFolder = company.addFolder(company.root(), "owner");
    AccessTree.Item ownersFile = company.addFile(ownersFolder, "owner");

    Map<Long, Permission> stranger = permissionsOf(company, caller("stranger", ROLE_ASSIGN));
    Map<Long, Permission> owner = permissionsOf(company, caller("owner", ROLE_ASSIGN));

    assertThat(stranger)
        .containsEntry(ownersFolder.id(), HIDDEN)
        .containsEntry(ownersFile.id(), HIDDEN);
    assertThat(owner)
        .containsEntry(ownersFolder.id(), Permission.of(1, true, true))
        .containsEntry(ownersFile.id(), Permission.of(1, false, true));
  }

  @Test
  void withNoDefaultAPolicyBeneathAFolderGivesItsOwnerNothingItDoesNotMatch() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    AccessTree.Item ownersFolder = company.addFolder(company.root(), "owner");
    AccessTree.Item othersFile = company.addFile(ownersFolder, "other");
    company.addPolicy(othersFile, Map.of("department", "sales"), 2);

    Map<Long, Permission> folderOwner = permissionsOf(company, caller("owner", ROLE_ASSIGN));

    assertThat(folderOwner).containsEntry(othersFile.id(), Permission.of(0, false, true));
  }

  @Test
  void aPolicyNamingAnAttributeTheCallerLacksGivesNothing() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    AccessTree.Item folder = company.addFolder(company.root(), "owner");
    company.addPolicy(company.root(), Map.of("department", "sales"), 4);

    Map<Long, Permission> outsider = permissionsOf(company, caller("stranger", ROLE_ASSIGN));
    Map<Long, Permission> salesperson = permissionsOf(company,
        new Caller("seller", Map.of("sub", "seller", "department", "sales"), ROLE_ASSIGN));

    assertThat(outsider).containsEntry(folder.id(), HIDDEN);
    assertThat(salesperson).containsEntry(folder.id(), Permission.of(4, true, false));
  }

  @Test
  void theRoleCapsWhatAPolicyGives() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    AccessTree.Item folder = company.addFolder(company.root(), "owner");
    company.addPolicy(company.root(), Map.of(), 5);
    Map<Integer, Integer> levelByRole = new LinkedHashMap<>();

    for (int roleLevel = 0; roleLevel <= ROLE_ASSIGN; roleLevel++) {
      Map<Long, Permission> seen = permissionsOf(company, caller("reader", roleLevel));
      levelByRole.put(roleLevel, dataLevelOf(seen.get(folder.id())));
    }

    Permission withRoleAssign = permissionsOf(company, caller("reader", ROLE_ASSIGN)).get(folder.id());
    Permission withRoleDelete = permissionsOf(company, caller("reader", ROLE_DELETE)).get(folder.id());

    assertThat(levelByRole).containsExactly(Map.entry(0, 0), Map.entry(1, 1), Map.entry(2, 2), Map.entry(3, 3),
        Map.entry(4, 4), Map.entry(5, 4));
    assertThat(withRoleAssign.canAssign()).isTrue();
    assertThat(withRoleDelete.canAssign()).isFalse();
  }

  @Test
  void theRootIsNeverAPermissionRow() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    company.addFolder(company.root(), "owner");
    company.addPolicy(company.root(), Map.of(), 5);

    Map<Long, Permission> anyone = permissionsOf(company, caller("anyone", ROLE_ASSIGN));

    assertThat(anyone).doesNotContainKey(company.root().id()).hasSize(1);
  }

  @Test
  void aCallerSeesNoItemOfAnotherCompany() {
    AccessTree acme = AccessTree.createdIn(fixtures, "acme");
    acme.addFolder(acme.root(), "owner");
    acme.addPolicy(acme.root(), Map.of(), 4);
    AccessTree globex = AccessTree.createdIn(fixtures, "globex");

    Map<Long, Permission> globexCaller = permissionsOf(globex, caller("owner", ROLE_ASSIGN));

    assertThat(globexCaller).isEmpty();
  }

  @Test
  void withoutAnyOfTheFourSettingsThereIsNoRow() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    company.addFolder(company.root(), "owner");
    company.addPolicy(company.root(), Map.of(), 4);
    Map<String, String> allSettings = ownerSettings(company, "5");

    for (String missing : allSettings.keySet()) {
      Map<String, String> incomplete = new HashMap<>(allSettings);
      incomplete.remove(missing);

      assertThat(nodeIdsReadWith(incomplete)).as("rows without %s", missing).isEmpty();
    }
  }

  @Test
  void aRoleLevelOutsideTheFiveRolesGivesNoRow() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    company.addFolder(company.root(), "owner");
    company.addPolicy(company.root(), Map.of(), 4);

    for (String roleLevel : List.of("6", "9", "-1", "x")) {
      Map<String, String> settings = ownerSettings(company, roleLevel);

      assertThat(nodeIdsReadWith(settings)).as("rows with role level %s", roleLevel).isEmpty();
    }
  }

  @Test
  void attributesThatDoNotNameTheCallerGiveNoRow() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    AccessTree.Item folder = company.addFolder(company.root(), "owner");
    company.addPolicy(folder, Map.of("sub", "ben"), 3);

    Map<Long, Permission> impostor = permissionsOf(company, new Caller("eve", Map.of("sub", "ben"), ROLE_ASSIGN));
    Map<Long, Permission> withoutSub = permissionsOf(company, new Caller("ben", Map.of(), ROLE_ASSIGN));
    Map<Long, Permission> ben = permissionsOf(company, caller("ben", ROLE_ASSIGN));

    assertThat(impostor).isEmpty();
    assertThat(withoutSub).isEmpty();
    assertThat(ben).containsEntry(folder.id(), Permission.of(3, true, false));
  }

  @Test
  @DisplayName("After a hand-over, a policy naming the former owner still grants them; the new owner is bound")
  void aHandOverMovesTheFolderButNotAPolicyThatNamesTheFormerOwner() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    company.addPolicy(company.root(), Map.of(), 4);
    AccessTree.Item hidden = company.addFolder(company.root(), "h");
    company.addPolicy(hidden, Map.of(), 0);
    AccessTree.Item folder = company.addFolder(hidden, "u1");
    AccessTree.Item file = company.addFile(folder, "u2");
    company.addPolicy(folder, Map.of("sub", "u1"), 4);

    fixtures.run("update node set owner = 'u3' where node_id = " + folder.id());

    Permission formerOwner = permissionsOf(company, caller("u1", ROLE_DELETE)).get(file.id());
    Permission newOwner = permissionsOf(company, caller("u3", ROLE_DELETE)).get(file.id());

    assertThat(dataLevelOf(formerOwner)).isEqualTo(4);
    assertThat(dataLevelOf(newOwner)).isZero();
  }

  @ParameterizedTest(name = "the owner''s row: {0}")
  @MethodSource("ownersRows")
  @DisplayName("a stand-in has an owner's place while the owner is marked inactive or is a user of another company")
  void aStandInHasThePlaceOfAnInactiveOwner(AccessTree.UserRow ownersRow, Permission expectedOfTheStandIn) {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    company.addPolicy(company.root(), Map.of(), 4);
    AccessTree.Item hidden = company.addFolder(company.root(), "h");
    company.addPolicy(hidden, Map.of(), 0);
    AccessTree.Item file = company.addFile(hidden, "u1");
    company.recordUser("u1", ownersRow);

    Map<Long, Permission> standIn = permissionsOf(company, new Caller("s", Map.of("sub", "s"), ROLE_ASSIGN, true));
    Map<Long, Permission> anotherCaller = permissionsOf(company, caller("s", ROLE_ASSIGN));

    assertThat(standIn).containsEntry(file.id(), expectedOfTheStandIn);
    assertThat(anotherCaller).containsEntry(file.id(), HIDDEN);
  }

  static Stream<Arguments> ownersRows() {
    Permission theOwnersPlace = Permission.of(1, false, true);

    return Stream.of(
        Arguments.of(AccessTree.UserRow.MARKED_INACTIVE, theOwnersPlace),
        Arguments.of(AccessTree.UserRow.IN_ANOTHER_COMPANY, theOwnersPlace),
        Arguments.of(AccessTree.UserRow.ACTIVE, HIDDEN),
        Arguments.of(AccessTree.UserRow.NONE, HIDDEN));
  }

  @Test
  @DisplayName("a stand-in's place is under their role: without the role assign they set no policy")
  void aStandInsPlaceIsUnderTheirRole() {
    AccessTree company = AccessTree.createdIn(fixtures, "acme");
    AccessTree.Item folder = company.addFolder(company.root(), "u1");
    company.addPolicy(company.root(), Map.of(), 4);
    company.addPolicy(folder, Map.of(), 0);
    company.recordUser("u1", AccessTree.UserRow.MARKED_INACTIVE);

    Map<Long, Permission> standIn = permissionsOf(company, new Caller("s", Map.of("sub", "s"), ROLE_DELETE, true));

    assertThat(standIn).containsEntry(folder.id(), Permission.of(4, true, false));
  }

  @Test
  @Timeout(300)
  void generatedTreesAgreeWithTheReference() {
    for (TreeShape shape : TreeShape.values()) {
      for (int seed = 1; seed <= SEEDS_PER_SHAPE; seed++) {
        Random random = new Random(seed * 31L + shape.ordinal());
        AccessTree company = AccessTree.createdIn(fixtures, shape.name().toLowerCase() + "-" + seed);
        shape.grow(company, random);
        RandomPolicies.placeOn(company, random);
        RandomPolicies.recordOwners(company, random);

        agreeForEveryCaller(company);
      }
    }
  }

  private void agreeForEveryCaller(AccessTree company) {
    List<Caller> readers = RandomPolicies.callers();
    Map<Caller, Map<Long, Permission>> seenByCaller = permissionsOfEach(company, readers);
    ReferenceAccess reference = new ReferenceAccess(company);

    for (Caller caller : readers) {
      Map<Long, Permission> expected = new LinkedHashMap<>();
      for (AccessTree.Item item : company.itemsBelowRoot()) {
        expected.put(item.id(), reference.of(caller, item));
      }

      assertThat(seenByCaller.get(caller)).as("permissions of %s", caller).isEqualTo(expected);
    }
  }

  private Map<Caller, Map<Long, Permission>> permissionsOfEach(AccessTree company, List<Caller> readers) {
    Map<Caller, Map<Long, Permission>> seenByCaller = Flux.fromIterable(readers)
        .flatMap(caller -> permissionsRead(company, caller).map(seen -> Map.entry(caller, seen)), READS_AT_ONCE)
        .collectMap(Map.Entry::getKey, Map.Entry::getValue)
        .block();

    return Objects.requireNonNull(seenByCaller);
  }

  private Map<Long, Permission> permissionsOf(AccessTree company, Caller caller) {
    return Objects.requireNonNull(permissionsRead(company, caller).block());
  }

  private Mono<Map<Long, Permission>> permissionsRead(AccessTree company, Caller caller) {
    CallerSettings settings = new CallerSettings(caller.sub(), company.companyId(),
        JSON.writeValueAsString(caller.attributes()), caller.roleLevel(), caller.standsIn());

    return callers.readAs(settings, ALL_PERMISSIONS, AccessDefinitionIT::permissionRow)
        .collectMap(Map.Entry::getKey, Map.Entry::getValue);
  }

  private static Map<String, String> ownerSettings(AccessTree company, String roleLevel) {
    return CallerDatabase.settingsOf("owner", company.companyId(), "{\"sub\":\"owner\"}", roleLevel);
  }

  private @Nullable List<Long> nodeIdsReadWith(Map<String, String> settings) {
    return callers.readWithSettings(settings, ALL_PERMISSIONS, row -> row.get("node_id", Long.class))
        .collectList()
        .block();
  }

  private static Map.Entry<Long, Permission> permissionRow(Readable row) {
    Permission permission = Permission.fromRow(row.get("visible", Boolean.class), row.get("can_list", Boolean.class),
        row.get("can_read", Boolean.class), row.get("can_write", Boolean.class), row.get("can_delete", Boolean.class),
        row.get("can_assign", Boolean.class));

    return Map.entry(Objects.requireNonNull(row.get("node_id", Long.class)), permission);
  }

  private static int dataLevelOf(Permission permission) {
    if (permission.canDelete()) {
      return 4;
    }
    if (permission.canWrite()) {
      return 3;
    }
    if (permission.canRead()) {
      return 2;
    }
    if (permission.visible()) {
      return 1;
    }
    return 0;
  }

  private static Caller caller(String sub, int roleLevel) {
    return new Caller(sub, Map.of("sub", sub), roleLevel);
  }

  record ScenarioPolicy(Map<String, String> subjects, int level) {
  }

  record Scenario(
      boolean boundAbove,
      @Nullable ScenarioPolicy policyOnTheFolder,
      @Nullable ScenarioPolicy policyOnTheFile,
      String caller,
      int expectedLevel) {
  }
}

package io.github.vadimbabich.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SourceVocabularyTest {

  private static final Path MAIN_SOURCES = Path.of("src/main/java");
  private static final Path CONTRACT = Path.of("../workspace-contract/src/main/openapi/workspace.yaml");
  private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
  private static final Path LOCAL_STACK = Path.of("../deploy/compose");
  private static final Path MAIN_RESOURCES = Path.of("src/main/resources");
  private static final Path DOMAIN_SOURCES = Path.of("../workspace-domain/src/main/java");
  private static final List<String> OLD_ACCESS_MODEL =
      List.of("mirror", "access_grant", "user_group", "group_membership", "/admin/realms");
  private static final Pattern WRITE_TO_ACCESS_RULES = Pattern.compile(
      "(insert\\s+into|merge\\s+into|copy)\\s+(\"?acl\"?\\s*\\.\\s*)?\"?access_(grant|policy)\"?"
          + "|write_default_policy\\s*\\(");
  private static final Pattern FUNCTION_DEFINITION = Pattern.compile(
      "create\\s+(or\\s+replace\\s+)?(function|procedure)\\b[^$]*(\\$\\w*\\$).*?\\3", Pattern.DOTALL);
  private static final Pattern FUNCTION_ALTERATION = Pattern.compile(
      "^\\s*alter\\s+(function|procedure)\\b[^;]*;", Pattern.MULTILINE);

  @Test
  void noMainCodeStatementNamesACollation() throws IOException {
    List<Path> sourcesNamingACollation = new ArrayList<>();

    for (Path javaSource : mainJavaSources()) {
      if (lowerCaseTextOf(javaSource).contains("collate")) {
        sourcesNamingACollation.add(javaSource);
      }
    }

    assertThat(sourcesNamingACollation)
        .as("the name column's collation is the schema's; a statement that names one bypasses its index")
        .isEmpty();
  }

  @Test
  void noMigrationOrLocalStackFileCreatesAUser() throws IOException {
    List<Path> filesCreatingUsers = new ArrayList<>();

    for (Path sourceRoot : List.of(MIGRATIONS, LOCAL_STACK)) {
      for (Path scriptFile : filesUnder(sourceRoot, ".sql", ".sh")) {
        if (lowerCaseTextOf(scriptFile).contains("insert into app_user")) {
          filesCreatingUsers.add(scriptFile);
        }
      }
    }

    assertThat(filesCreatingUsers).as("a user row is created by the user's first request only").isEmpty();
  }

  @Test
  void noMigrationGrantsAccess() throws IOException {
    List<Path> migrationsGrantingAccess = new ArrayList<>();

    for (Path migration : filesUnder(MIGRATIONS, ".sql")) {
      if (writesAccessRules(lowerCaseTextOf(migration))) {
        migrationsGrantingAccess.add(migration);
      }
    }

    assertThat(migrationsGrantingAccess)
        .as("grants and policies belong to the compose seed and to test fixtures, never to the schema's history;"
            + " a function a migration only defines or alters may write them")
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "insert into acl.access_policy (company_id, node_id, attributes, level) values (1, 2, '{}', 4);",
      "copy acl.access_policy from stdin;",
      "merge into acl.access_policy p using node n on false when not matched then insert values (n.company_id);",
      "do $$ begin insert into acl.access_policy (company_id) values (1); end $$;",
      "do $body$ begin insert into acl.access_policy (company_id) values (1); end $body$;",
      "select acl.write_default_policy(company_id) from company;",
      "create function acl.f() returns void language sql as $$ select 1 $$;\nselect acl.write_default_policy(1);",
      "alter function acl.write_default_policy(bigint) set search_path = public;\nselect acl.write_default_policy(1);",
      "-- like v18, we alter function settings here\nselect acl.write_default_policy(1);"
  })
  void aMigrationStatementThatWritesAPolicyIsCaught(String migrationText) {
    assertThat(writesAccessRules(migrationText)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      """
          create function acl.write_default_policy(p_company bigint) returns void language sql as $$
            insert into acl.access_policy (company_id) values (p_company)
          $$;""",
      "create or replace function acl.g() returns void language plpgsql as $fn$ begin "
          + "insert into acl.access_policy (company_id) values (1); end $fn$;",
      "create table acl.access_policy (company_id bigint);",
      "alter function acl.write_default_policy(bigint) set search_path = pg_catalog, public, pg_temp;"
  })
  void aFunctionAMigrationOnlyDefinesMayWriteAPolicy(String migrationText) {
    assertThat(writesAccessRules(migrationText)).isFalse();
  }

  @Test
  void noMainSourceOrSettingNamesTheOldAccessModelOrTheAdminApi() throws IOException {
    List<String> namings = new ArrayList<>();

    for (Path mainFile : mainSourcesAndSettings()) {
      String mainText = lowerCaseTextOf(mainFile);

      for (String oldName : OLD_ACCESS_MODEL) {
        if (mainText.contains(oldName)) {
          namings.add(mainFile + " names " + oldName);
        }
      }
    }

    assertThat(namings)
        .as("access is decided by roles in the token and policies in the database; nothing reads groups or Keycloak")
        .isEmpty();
  }

  @Test
  void theContractNeverSaysTenant() throws IOException {
    assertThat(lowerCaseTextOf(CONTRACT)).doesNotContain("tenant");
  }

  private static List<Path> mainSourcesAndSettings() throws IOException {
    List<Path> mainFiles = new ArrayList<>(mainJavaSources());
    mainFiles.addAll(filesUnder(DOMAIN_SOURCES, ".java"));
    mainFiles.addAll(filesUnder(MAIN_RESOURCES, ".yaml", ".properties", ".json"));

    return mainFiles;
  }

  private static boolean writesAccessRules(String migrationText) {
    String withoutDefinitions = FUNCTION_DEFINITION.matcher(migrationText).replaceAll("");
    String statementsRun = FUNCTION_ALTERATION.matcher(withoutDefinitions).replaceAll("");

    return WRITE_TO_ACCESS_RULES.matcher(statementsRun).find();
  }

  private static List<Path> mainJavaSources() throws IOException {
    return filesUnder(MAIN_SOURCES, ".java");
  }

  private static List<Path> filesUnder(Path sourceRoot, String... suffixes) throws IOException {
    List<Path> matchingFiles = new ArrayList<>();

    try (Stream<Path> paths = Files.walk(sourceRoot)) {
      for (Path path : paths.toList()) {
        if (endsWithAny(path, suffixes)) {
          matchingFiles.add(path);
        }
      }
    }

    assertThat(matchingFiles).as("files under %s", sourceRoot.toAbsolutePath()).isNotEmpty();
    return matchingFiles;
  }

  private static boolean endsWithAny(Path path, String... suffixes) {
    for (String suffix : suffixes) {
      if (path.toString().endsWith(suffix)) {
        return true;
      }
    }

    return false;
  }

  private static String lowerCaseTextOf(Path file) throws IOException {
    return Files.readString(file).toLowerCase(Locale.ROOT);
  }
}

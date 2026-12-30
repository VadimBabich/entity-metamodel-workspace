package io.github.vadimbabich.workspace;

import static io.github.vadimbabich.workspace.support.TestCallers.ADMINISTRATOR_ROLE;
import static io.github.vadimbabich.workspace.support.TestCallers.API_ROLES;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.support.ContractDocument;
import io.github.vadimbabich.workspace.support.ContractDocument.Operation;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ContractTest {

  private static final Pattern LOWER_CAMEL_CASE = Pattern.compile("[a-z][a-zA-Z0-9]*");
  private static final Pattern UPPER_SNAKE_CASE = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");
  private static final Pattern SORT_KEY = Pattern.compile("-?[a-z][a-zA-Z0-9]*");
  private static final Pattern KEBAB_CASE_SEGMENT = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
  private static final Pattern IDENTIFIER_SEGMENT = Pattern.compile("\\{[a-z][a-zA-Z0-9]*Id}");
  private static final Path MESSAGES = Path.of("src/main/resources/messages.properties");
  private static final String SHARED_RESPONSE = "#/components/responses/";
  private static final String SHARED_SCHEMA = "#/components/schemas/";
  private static final String SHARED_PARAMETER = "#/components/parameters/";
  private static final String IDENTIFIER_REFERENCE = SHARED_SCHEMA + "Identifier";
  private static final String IDENTIFIER_PATTERN = "^[A-Za-z0-9_-]+$";
  private static final int MAXIMUM_NESTING = 3;
  private static final Set<String> PATHS_OF_THE_ADMINISTRATOR = Set.of(
      "/api/v1/user-status-changes", "/api/v1/company/usage", "/api/v1/company/user-usage",
      "/api/v1/company/storage-limit", "/api/v1/user-storage-limit-changes",
      "/api/v1/audit-records");
  private static final String API_ID = "55c74d5c-1319-4efe-91fa-ecdd7d7159ba";
  private static final Set<String> SEARCH_PARAMETERS = Set.of(
      "sort", "q", "sizeGte", "sizeLte", "createdFrom", "createdBefore", "modifiedFrom", "modifiedBefore",
      "mediaKind", "contentType", "contentTypePrefix", "metadata", "hasThumbnail", "tag", "tagAny", "untagged");

  // A purge removes at once, or accepts the work for later. Content is served whole, or the range asked for.
  private static final Map<String, Integer> SUCCESSES_OF_AN_OPERATION = Map.of(
      "purgeItem", 2, "getFileContent", 2, "getVersionContent", 2);
  private static final Set<String> READS_OF_CONTENT = Set.of("getFileContent", "getVersionContent");
  private static final String READ_OF_A_THUMBNAIL = "getFileThumbnail";
  private static final Set<String> WRITES_OF_CONTENT = Set.of("uploadFile", "replaceFileContent");
  private static final Set<String> WRITES_A_STORAGE_LIMIT_REFUSES =
      Set.of("uploadFile", "replaceFileContent", "copyItem");

  private static final Map<?, ?> CONTRACT_DOCUMENT = ContractDocument.document();

  @Test
  void theContractOffersExactlyTheseOperations() {
    List<String> operations = new ArrayList<>();

    for (Operation operation : ContractDocument.operations()) {
      operations.add(operation.method() + " " + operation.path());
    }

    assertThat(operations).containsExactlyInAnyOrder(
        "get /api/v1/top-level-folders",
        "post /api/v1/top-level-folders",
        "get /api/v1/folders/{folderId}/children",
        "post /api/v1/folders/{folderId}/children",
        "get /api/v1/folders/{folderId}/descendants",
        "get /api/v1/folders/{folderId}/tree",
        "get /api/v1/me/shared-items",
        "get /api/v1/me/usage",
        "get /api/v1/me/audit-records",
        "get /api/v1/items/{itemId}",
        "patch /api/v1/items/{itemId}",
        "delete /api/v1/items/{itemId}",
        "get /api/v1/items/{itemId}/policies",
        "put /api/v1/items/{itemId}/policies",
        "put /api/v1/items/{itemId}/owner",
        "post /api/v1/items/{itemId}/copies",
        "get /api/v1/items/{itemId}/tags",
        "post /api/v1/items/{itemId}/tags",
        "put /api/v1/items/{itemId}/tags",
        "delete /api/v1/items/{itemId}/tags/{tagId}",
        "get /api/v1/tags",
        "post /api/v1/folders/{folderId}/files",
        "get /api/v1/files/{fileId}/content",
        "put /api/v1/files/{fileId}/content",
        "get /api/v1/files/{fileId}/thumbnail",
        "get /api/v1/files/{fileId}/versions",
        "get /api/v1/files/{fileId}/versions/{versionId}/content",
        "get /api/v1/trash",
        "delete /api/v1/trash/{itemId}",
        "post /api/v1/trash/{itemId}/restoration",
        "get /api/v1/operations/{operationId}",
        "post /api/v1/user-status-changes",
        "get /api/v1/company/usage",
        "get /api/v1/company/user-usage",
        "put /api/v1/company/storage-limit",
        "post /api/v1/user-storage-limit-changes",
        "get /api/v1/audit-records");
  }

  @Test
  void searchIsTheSameParametersOnEveryCollectionReadAndNowhereElse() {
    Set<String> collectionReads = Set.of(
        "/api/v1/top-level-folders", "/api/v1/folders/{folderId}/children", "/api/v1/folders/{folderId}/descendants");

    for (Operation operation : ContractDocument.operations()) {
      Set<String> searchParameters = parameterNamesOf(operation);
      searchParameters.retainAll(SEARCH_PARAMETERS);

      boolean readsACollection = "get".equals(operation.method()) && collectionReads.contains(operation.path());

      if (readsACollection) {
        assertThat(searchParameters).as(operation.path()).isEqualTo(SEARCH_PARAMETERS);
      } else {
        assertThat(searchParameters).as(operation.path()).isEmpty();
      }
    }
  }

  @Test
  void theAuditTrailIsReadNewestFirstUnlessAProgramAsksForTheTransactionNumbers() {
    assertThat(entriesOf(mapOf(schemas().get("AuditOrder"))))
        .containsEntry("enum", List.of("NEWEST_FIRST", "TRANSACTION_NUMBER"))
        .containsEntry("default", "NEWEST_FIRST");
  }

  @Test
  void everySuccessfulResponseIsJsonOrHasNoBodyButAFilesContent() {
    for (Operation operation : ContractDocument.operations()) {
      Set<Object> expectedMediaTypes = Set.of("application/json");

      String operationId = textOf(operation.definition().get("operationId"));

      if (READS_OF_CONTENT.contains(operationId)) {
        expectedMediaTypes = Set.of("*/*");
      }

      if (READ_OF_A_THUMBNAIL.equals(operationId)) {
        expectedMediaTypes = Set.of("image/png");
      }

      Map<?, ?> responses = mapOf(operation.definition().get("responses"));

      for (Map.Entry<?, ?> response : responses.entrySet()) {
        Map<?, ?> responseDefinition = mapOf(response.getValue());
        boolean successful = String.valueOf(response.getKey()).startsWith("2");

        if (successful && responseDefinition.containsKey("content")) {
          Set<Object> mediaTypes = Set.copyOf(mapOf(responseDefinition.get("content")).keySet());

          assertThat(mediaTypes)
              .as("%s %s %s", operation.method(), operation.path(), response.getKey())
              .isEqualTo(expectedMediaTypes);
        }
      }
    }
  }

  @Test
  void anUploadsBodyIsTheFilesBytesAloneInAnyMediaType() {
    Set<String> uploads = new HashSet<>();

    for (Operation operation : ContractDocument.operations()) {
      String operationId = textOf(operation.definition().get("operationId"));

      if (WRITES_OF_CONTENT.contains(operationId)) {
        Map<?, ?> requestBody = mapOf(operation.definition().get("requestBody"));

        uploads.add(operationId);
        assertThat(Set.copyOf(mapOf(requestBody.get("content")).keySet())).as(operationId).isEqualTo(Set.of("*/*"));
      }
    }

    assertThat(uploads).isEqualTo(WRITES_OF_CONTENT);
  }

  @Test
  void everyOperationRequiresExactlyOneRoleAndOnlyTheNamedPathsTheAdministrators() {
    for (Operation operation : ContractDocument.operations()) {
      List<String> rolesOfItsKind = API_ROLES;

      if (PATHS_OF_THE_ADMINISTRATOR.contains(operation.path())) {
        rolesOfItsKind = List.of(ADMINISTRATOR_ROLE);
      }

      assertThat(operation.requiredRoles())
          .as("%s %s", operation.method(), operation.path())
          .hasSize(1)
          .isSubsetOf(rolesOfItsKind);
    }
  }

  @Test
  void everyOperationsGeneratedRoleCheckIsTheRoleItsSecurityRequirementNames() {
    for (Operation operation : ContractDocument.operations()) {
      String requiredRole = operation.requiredRoles().getFirst();

      assertThat(entriesOf(operation.definition()))
          .as("%s %s", operation.method(), operation.path())
          .containsEntry("x-spring-security-pre-authorize", "hasAuthority('" + requiredRole + "')");
    }
  }

  @Test
  void everyOperationsDescriptionNamesTheRoleItRequires() {
    for (Operation operation : ContractDocument.operations()) {
      String requiredRole = operation.requiredRoles().getFirst();

      assertThat(String.valueOf(operation.definition().get("description")))
          .as("%s %s", operation.method(), operation.path())
          .contains("Requires the `" + requiredRole + "` role.");
    }
  }

  @Test
  void everyOperationThatRequiresARoleDocumentsTheRefusal() {
    for (Operation operation : ContractDocument.operations()) {
      Map<?, ?> responses = mapOf(operation.definition().get("responses"));
      String expectedRefusal = "PermissionDenied";

      if (WRITES_A_STORAGE_LIMIT_REFUSES.contains(textOf(operation.definition().get("operationId")))) {
        expectedRefusal = "PermissionDeniedOrQuotaExceeded";
      }

      assertThat(entriesOf(mapOf(responses.get("403"))))
          .as("%s %s", operation.method(), operation.path())
          .containsEntry("$ref", SHARED_RESPONSE + expectedRefusal);
    }
  }

  @Test
  void everyOperationThatChangesSomethingRequiresTheWriteRoleAtLeastOrTheAdministrators() {
    List<String> rolesThatWrite = new ArrayList<>(API_ROLES.subList(API_ROLES.indexOf("write"), API_ROLES.size()));
    rolesThatWrite.add(ADMINISTRATOR_ROLE);

    for (Operation operation : ContractDocument.operations()) {
      if (!"get".equals(operation.method())) {
        assertThat(operation.requiredRoles())
            .as("%s %s", operation.method(), operation.path())
            .isSubsetOf(rolesThatWrite);
      }
    }
  }

  @Test
  void everyBodyThatNamesAUserNamesThemAsAPolicyDoes() {
    Map<?, ?> subjectOfAPolicy = subjectPropertyOf("PolicyAttributes");

    for (String bodyNamingAUser : List.of("UserStatusChange", "NewOwner", "UserStorageLimitChange")) {
      Map<?, ?> subjectOfTheBody = subjectPropertyOf(bodyNamingAUser);

      for (String bound : List.of("type", "minLength", "maxLength", "pattern")) {
        assertThat(subjectOfTheBody.get(bound))
            .as("%s of %s", bound, bodyNamingAUser)
            .isNotNull()
            .isEqualTo(subjectOfAPolicy.get(bound));
      }
    }
  }

  private static Map<?, ?> subjectPropertyOf(String schemaName) {
    Map<?, ?> schema = mapOf(schemas().get(schemaName));
    Map<?, ?> properties = mapOf(schema.get("properties"));

    return mapOf(properties.get("subject"));
  }

  @Test
  void aNameIsBoundedWhereverARequestGivesOne() {
    assertThat(entriesOf(mapOf(schemas().get("ItemName"))))
        .containsEntry("type", "string")
        .containsEntry("minLength", 1)
        .containsEntry("maxLength", 255);

    for (String requestBody : List.of("NewFolder", "ItemChanges")) {
      Map<?, ?> members = mapOf(mapOf(schemas().get(requestBody)).get("properties"));

      assertThat(entriesOf(mapOf(members.get("name"))))
          .as("the name of %s", requestBody)
          .containsEntry("$ref", SHARED_SCHEMA + "ItemName");
    }
  }

  @Test
  void aPatchIsAJsonMergePatch() {
    for (Operation operation : ContractDocument.operations()) {
      if ("patch".equals(operation.method())) {
        Map<?, ?> requestBody = mapOf(operation.definition().get("requestBody"));

        assertThat(Set.copyOf(mapOf(requestBody.get("content")).keySet()))
            .as("%s %s", operation.method(), operation.path())
            .isEqualTo(Set.of("application/merge-patch+json"));
      }
    }
  }

  @Test
  void theApiIsIdentifiedAndNamesWhereToAskAboutIt() {
    Map<?, ?> info = mapOf(CONTRACT_DOCUMENT.get("info"));
    Map<?, ?> contact = mapOf(info.get("contact"));

    assertThat(textOf(info.get("x-api-id"))).as("the API identifier never changes").isEqualTo(API_ID);

    assertThat(textOf(contact.get("url"))).startsWith("https://");
    assertThat(contact.containsKey("email")).as("no personal address in the contract").isFalse();
  }

  @Test
  void everyOperationIsNamedSummarizedDescribedAndTaggedOnce() {
    Set<String> declaredTags = declaredTagsWithDescriptions();
    Set<String> operationIds = new HashSet<>();

    for (Operation operation : ContractDocument.operations()) {
      Map<?, ?> definition = operation.definition();
      String operationId = textOf(definition.get("operationId"));
      List<?> tags = listOf(definition.get("tags"));

      assertThat(operationId).matches(LOWER_CAMEL_CASE);
      assertThat(operationIds.add(operationId)).as("unique operationId %s", operationId).isTrue();
      assertThat(textOf(definition.get("summary"))).as("%s summary", operationId).isNotBlank();
      assertThat(textOf(definition.get("description"))).as("%s description", operationId).isNotBlank();

      assertThat(tags).as("%s tags", operationId).hasSize(1);
      assertThat(declaredTags).as("%s tag is declared", operationId).contains(textOf(tags.getFirst()));
    }
  }

  @Test
  void everyOperationListsItsSuccessesFirstThenSharedErrorsAndADefault() {
    for (Operation operation : ContractDocument.operations()) {
      List<String> statuses = new ArrayList<>();
      Map<?, ?> responses = mapOf(operation.definition().get("responses"));

      for (Object status : responses.keySet()) {
        statuses.add(String.valueOf(status));
      }

      int successes = SUCCESSES_OF_AN_OPERATION.getOrDefault(operation.definition().get("operationId"), 1);

      assertThat(statuses.subList(0, successes)).as("first responses of %s", operation.path())
          .allSatisfy(status -> assertThat(status).startsWith("2"));
      assertThat(statuses).filteredOn(status -> status.startsWith("2")).hasSize(successes);
      assertThat(statuses).contains("default");

      for (String status : statuses.subList(successes, statuses.size())) {
        Map<?, ?> errorResponse = mapOf(responses.get(status));
        String reference = textOf(errorResponse.get("$ref"));

        assertThat(reference).as("%s of %s", status, operation.path()).startsWith(SHARED_RESPONSE);
      }
    }
  }

  @Test
  void sharedErrorResponsesAreDescriptionOnly() {
    Map<?, ?> sharedResponses = mapOf(mapOf(CONTRACT_DOCUMENT.get("components")).get("responses"));

    for (Map.Entry<?, ?> sharedResponse : sharedResponses.entrySet()) {
      Map<?, ?> definition = mapOf(sharedResponse.getValue());

      assertThat(textOf(definition.get("description"))).as("%s", sharedResponse.getKey()).isNotBlank();
      assertThat(definition.containsKey("content")).as("%s declares no content", sharedResponse.getKey()).isFalse();
    }
  }

  @Test
  void pathsAreKebabCaseWithIdentifiersAsSegmentsAndShallowNesting() {
    for (Object path : mapOf(CONTRACT_DOCUMENT.get("paths")).keySet()) {
      String pathText = String.valueOf(path);
      int identifierSegments = 0;

      assertThat(pathText).as(pathText).startsWith("/").doesNotEndWith("/");

      for (String segment : pathText.substring(1).split("/")) {
        if (IDENTIFIER_SEGMENT.matcher(segment).matches()) {
          identifierSegments++;
          continue;
        }

        assertThat(segment).as("segment of %s", pathText).matches(KEBAB_CASE_SEGMENT);
      }

      assertThat(identifierSegments).as("nesting of %s", pathText).isLessThanOrEqualTo(MAXIMUM_NESTING);
    }
  }

  @Test
  void everyPathParameterIsTheSharedIdentifier() {
    for (Operation operation : ContractDocument.operations()) {
      for (Map<?, ?> parameter : parametersOf(operation)) {
        if ("path".equals(parameter.get("in"))) {
          assertThat(entriesOf(mapOf(parameter.get("schema"))))
              .as("%s %s, path parameter %s", operation.method(), operation.path(), parameter.get("name"))
              .containsEntry("$ref", IDENTIFIER_REFERENCE);
        }
      }
    }
  }

  @Test
  void theIdentifierIsABoundedOpaqueString() {
    assertThat(entriesOf(identifierSchema()))
        .containsEntry("type", "string")
        .containsEntry("minLength", 1)
        .containsEntry("maxLength", 64)
        .containsEntry("pattern", IDENTIFIER_PATTERN)
        .doesNotContainKeys("format", "minimum", "maximum");
  }

  @Test
  void everyMemberNamedAsAnIdentifierIsTheSharedIdentifier() {
    List<Map<?, ?>> identifierMembers = new ArrayList<>();

    for (Object schema : schemas().values()) {
      Map<?, ?> definition = mapOf(schema);

      if (definition.containsKey("properties")) {
        for (Map.Entry<?, ?> property : mapOf(definition.get("properties")).entrySet()) {
          if (isIdentifierName(String.valueOf(property.getKey()))) {
            identifierMembers.add(mapOf(property.getValue()));
          }
        }
      }
    }

    assertThat(identifierMembers).isNotEmpty().allSatisfy(member -> assertThat(entriesOf(withoutNull(member)))
        .containsEntry("$ref", IDENTIFIER_REFERENCE));
  }

  @Test
  void anItemsVersionIsAnIdentifier() {
    Map<?, ?> itemSchema = mapOf(schemas().get("Item"));
    Map<?, ?> itemOwnMembers = mapOf(listOf(itemSchema.get("allOf")).get(1));
    Map<?, ?> version = mapOf(mapOf(itemOwnMembers.get("properties")).get("version"));

    assertThat(entriesOf(version)).containsEntry("$ref", IDENTIFIER_REFERENCE);
  }

  @Test
  void theIdentifierPatternAdmitsAUuidAndALongDecimalAndNoPathSyntax() {
    Pattern identifierPattern = Pattern.compile(IDENTIFIER_PATTERN);

    assertThat(List.of("0190b8e4-5c3a-7d2e-9f10-2a3b4c5d6e7f", "9223372036854775807", "ab_C-9"))
        .allMatch(admitted -> identifierPattern.matcher(admitted).matches());
    assertThat(List.of(".", "..", "~", "/", "%", "a b", ""))
        .noneMatch(refused -> identifierPattern.matcher(refused).matches());
  }

  @Test
  void noIdentifierDescriptionCallsItANumber() {
    Map<?, ?> sharedResponses = mapOf(mapOf(CONTRACT_DOCUMENT.get("components")).get("responses"));
    Map<?, ?> itemNotFound = mapOf(sharedResponses.get("ItemNotFound"));

    List<String> descriptions = new ArrayList<>();
    descriptions.add(textOf(identifierSchema().get("description")));
    descriptions.add(textOf(itemNotFound.get("description")));

    for (Operation operation : ContractDocument.operations()) {
      for (Map<?, ?> parameter : parametersOf(operation)) {
        if ("path".equals(parameter.get("in"))) {
          descriptions.add(textOf(parameter.get("description")));
        }
      }
    }

    assertThat(descriptions).hasSize(28).allSatisfy(description -> assertThat(description.toLowerCase(Locale.ROOT))
        .doesNotContain("number", "integer", "numeric"));
  }

  @Test
  void everyEnumConstantOfABodyIsUpperSnakeCase() {
    Set<String> sortKeySchemas = sortKeySchemaNames();

    for (Map.Entry<?, ?> schema : schemas().entrySet()) {
      Map<?, ?> definition = mapOf(schema.getValue());
      boolean bodyEnum = definition.containsKey("enum") && !sortKeySchemas.contains(textOf(schema.getKey()));

      if (bodyEnum) {
        assertThat(listOf(definition.get("enum"))).as("%s", schema.getKey())
            .allSatisfy(constant -> assertThat(String.valueOf(constant)).matches(UPPER_SNAKE_CASE));
      }
    }
  }

  @Test
  void everySortKeyIsAPropertyNameWithAnOptionalMinus() {
    Set<String> sortKeySchemas = sortKeySchemaNames();

    assertThat(sortKeySchemas).isNotEmpty();

    for (String sortKeySchema : sortKeySchemas) {
      Map<?, ?> definition = mapOf(schemas().get(sortKeySchema));

      assertThat(listOf(definition.get("enum"))).as("%s", sortKeySchema)
          .allSatisfy(constant -> assertThat(String.valueOf(constant)).matches(SORT_KEY));
    }
  }

  @Test
  void theUnsupportedSortDetailNamesEverySortKey() throws IOException {
    Properties messages = new Properties();

    try (Reader bundle = Files.newBufferedReader(MESSAGES, StandardCharsets.UTF_8)) {
      messages.load(bundle);
    }

    String detail = messages.getProperty("problem.unsupported-sort.detail");

    for (String sortKeySchema : sortKeySchemaNames()) {
      Map<?, ?> definition = mapOf(schemas().get(sortKeySchema));

      for (Object sortKey : listOf(definition.get("enum"))) {
        String quotedKey = Pattern.quote(String.valueOf(sortKey));
        Pattern namedAsAWholeKey = Pattern.compile("(?<![-\\w])" + quotedKey + "(?![-\\w])");

        assertThat(detail).as("%s", sortKey).containsPattern(namedAsAWholeKey);
      }
    }
  }

  @Test
  void theSearchTextParameterSaysItTravelsInTheRequestUrl() {
    Map<?, ?> sharedParameters = mapOf(mapOf(CONTRACT_DOCUMENT.get("components")).get("parameters"));
    Map<?, ?> searchText = mapOf(sharedParameters.get("SearchText"));

    assertThat(entriesOf(searchText)).containsEntry("name", "q");
    assertThat(textOf(searchText.get("description"))).contains("request URL");
  }

  @Test
  void everyIntegerPropertyHasAFormat() {
    for (Map<?, ?> property : propertiesNamed(_ -> true)) {
      if ("integer".equals(property.get("type"))) {
        assertThat(property.get("format")).as("integer property %s", property).isNotNull();
      }
    }
  }

  private static List<Map<?, ?>> parametersOf(Operation operation) {
    List<Map<?, ?>> parameters = new ArrayList<>();

    if (!operation.definition().containsKey("parameters")) {
      return parameters;
    }

    for (Object parameter : listOf(operation.definition().get("parameters"))) {
      parameters.add(resolvedParameter(mapOf(parameter)));
    }

    return parameters;
  }

  private static Set<String> parameterNamesOf(Operation operation) {
    Set<String> parameterNames = new HashSet<>();

    for (Map<?, ?> parameter : parametersOf(operation)) {
      parameterNames.add(textOf(parameter.get("name")));
    }

    return parameterNames;
  }

  private static Set<String> sortKeySchemaNames() {
    Set<String> sortKeySchemas = new HashSet<>();

    for (Operation operation : ContractDocument.operations()) {
      for (Map<?, ?> parameter : parametersOf(operation)) {
        Map<?, ?> parameterSchema = mapOf(parameter.get("schema"));
        boolean sortParameter = "sort".equals(parameter.get("name")) && parameterSchema.containsKey("items");

        if (sortParameter) {
          String itemsReference = textOf(mapOf(parameterSchema.get("items")).get("$ref"));
          sortKeySchemas.add(itemsReference.substring(SHARED_SCHEMA.length()));
        }
      }
    }

    return sortKeySchemas;
  }

  private static Map<?, ?> identifierSchema() {
    return mapOf(schemas().get("Identifier"));
  }

  private static Map<?, ?> schemas() {
    return mapOf(mapOf(CONTRACT_DOCUMENT.get("components")).get("schemas"));
  }

  private static List<Map<?, ?>> propertiesNamed(Predicate<String> nameMatches) {
    List<Map<?, ?>> matchingProperties = new ArrayList<>();

    for (Object schema : schemas().values()) {
      Map<?, ?> definition = mapOf(schema);

      if (!definition.containsKey("properties")) {
        continue;
      }

      for (Map.Entry<?, ?> property : mapOf(definition.get("properties")).entrySet()) {
        if (nameMatches.test(String.valueOf(property.getKey()))) {
          matchingProperties.add(resolved(mapOf(property.getValue())));
        }
      }
    }

    return matchingProperties;
  }

  private static Set<String> declaredTagsWithDescriptions() {
    Set<String> declaredTags = new HashSet<>();

    for (Object tag : listOf(CONTRACT_DOCUMENT.get("tags"))) {
      Map<?, ?> tagDefinition = mapOf(tag);

      assertThat(textOf(tagDefinition.get("description"))).as("tag %s", tagDefinition.get("name")).isNotBlank();
      declaredTags.add(textOf(tagDefinition.get("name")));
    }

    return declaredTags;
  }

  private static Map<?, ?> resolvedParameter(Map<?, ?> parameter) {
    if (!parameter.containsKey("$ref")) {
      return parameter;
    }

    String reference = textOf(parameter.get("$ref"));
    Map<?, ?> sharedParameters = mapOf(mapOf(CONTRACT_DOCUMENT.get("components")).get("parameters"));

    assertThat(reference).startsWith(SHARED_PARAMETER);
    return mapOf(sharedParameters.get(reference.substring(SHARED_PARAMETER.length())));
  }

  private static Map<?, ?> resolved(Map<?, ?> schema) {
    if (!schema.containsKey("$ref")) {
      return schema;
    }

    String reference = textOf(schema.get("$ref"));

    assertThat(reference).startsWith(SHARED_SCHEMA);
    return mapOf(schemas().get(reference.substring(SHARED_SCHEMA.length())));
  }

  // A nullable member states its type as the first of two alternatives.
  private static Map<?, ?> withoutNull(Map<?, ?> member) {
    if (!member.containsKey("oneOf")) {
      return member;
    }

    List<?> alternatives = listOf(member.get("oneOf"));

    assertThat(alternatives).hasSize(2);
    assertThat(entriesOf(mapOf(alternatives.getLast()))).containsEntry("type", "null");

    return mapOf(alternatives.getFirst());
  }

  private static boolean isIdentifierName(String name) {
    return name.equals("id") || name.endsWith("Id");
  }

  private static Map<Object, Object> entriesOf(Map<?, ?> node) {
    return new LinkedHashMap<>(node);
  }

  private static Map<?, ?> mapOf(Object node) {
    assertThat(node).isInstanceOf(Map.class);
    return (Map<?, ?>) node;
  }

  private static List<?> listOf(Object node) {
    assertThat(node).isInstanceOf(List.class);
    return (List<?>) node;
  }

  private static String textOf(Object node) {
    assertThat(node).isInstanceOf(String.class);
    return (String) node;
  }
}

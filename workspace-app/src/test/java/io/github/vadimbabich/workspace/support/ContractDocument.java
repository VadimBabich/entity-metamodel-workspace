package io.github.vadimbabich.workspace.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.Yaml;

public final class ContractDocument {

  public static final Path AUTHORED_DOCUMENT = Path.of("../workspace-contract/src/main/openapi/workspace.yaml");
  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");
  private static final String BEARER_SCHEME = "bearerAuth";

  private ContractDocument() {
  }

  public static Map<?, ?> document() {
    try {
      String contractYaml = Files.readString(AUTHORED_DOCUMENT);
      Object contractRoot = new Yaml().load(contractYaml);

      return mapOf(contractRoot);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }

  public static List<Operation> operations() {
    List<Operation> operations = new ArrayList<>();

    for (Map.Entry<?, ?> path : mapOf(document().get("paths")).entrySet()) {
      for (Map.Entry<?, ?> pathItem : mapOf(path.getValue()).entrySet()) {
        String key = String.valueOf(pathItem.getKey());

        if (HTTP_METHODS.contains(key)) {
          operations.add(new Operation(key, String.valueOf(path.getKey()), mapOf(pathItem.getValue())));
        }
      }
    }

    return List.copyOf(operations);
  }

  private static Map<?, ?> mapOf(Object node) {
    if (!(node instanceof Map<?, ?> map)) {
      throw new IllegalStateException("the contract has no mapping where one is expected: " + node);
    }

    return map;
  }

  public record Operation(String method, String path, Map<?, ?> definition) {

    /** The roles the operation's own security requirement names; empty when it names none. */
    public List<String> requiredRoles() {
      List<String> roles = new ArrayList<>();

      if (!(definition.get("security") instanceof List<?> requirements)) {
        return List.of();
      }

      for (Object requirement : requirements) {
        if (requirement instanceof Map<?, ?> schemes && schemes.get(BEARER_SCHEME) instanceof List<?> named) {
          for (Object role : named) {
            roles.add(String.valueOf(role));
          }
        }
      }

      return List.copyOf(roles);
    }
  }
}

package io.github.vadimbabich.workspace.audit;

import io.github.vadimbabich.workspace.web.WireIdentifiers;
import java.util.Optional;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPattern.PathMatchInfo;
import org.springframework.web.util.pattern.PathPatternParser;

/** Read from the method and path, because a refusal by role comes before an operation is chosen. */
record RefusedRequest(String action, Optional<Long> itemId, boolean inTrash) {

  private static final String ITEM_ID = "itemId";
  private static final PathPattern LIVE_ITEM = parsed("/api/v1/{collection:folders|files|items}/{itemId}/**");
  private static final PathPattern TRASHED_ITEM = parsed("/api/v1/trash/{itemId}/**");

  static RefusedRequest of(ServerHttpRequest request) {
    String action = actionOf(request.getMethod());
    PathContainer path = request.getPath().pathWithinApplication();
    PathMatchInfo trashedItem = TRASHED_ITEM.matchAndExtract(path);

    if (trashedItem != null) {
      return new RefusedRequest(action, itemIdIn(trashedItem), true);
    }

    PathMatchInfo liveItem = LIVE_ITEM.matchAndExtract(path);

    if (liveItem != null) {
      return new RefusedRequest(action, itemIdIn(liveItem), false);
    }

    return new RefusedRequest(action, Optional.empty(), false);
  }

  /** Refused for a live item the body names, so the item in the path no longer counts. */
  RefusedRequest naming(Optional<Long> referencedItemId) {
    return new RefusedRequest(action, referencedItemId, false);
  }

  private static String actionOf(HttpMethod method) {
    return switch (method.name()) {
      case "POST" -> "create";
      case "PUT", "PATCH" -> "update";
      case "DELETE" -> "delete";
      default -> "read";
    };
  }

  private static Optional<Long> itemIdIn(PathMatchInfo matchedPath) {
    String wireId = matchedPath.getUriVariables().getOrDefault(ITEM_ID, "");

    return WireIdentifiers.storedIdIn(wireId);
  }

  private static PathPattern parsed(String pattern) {
    return PathPatternParser.defaultInstance.parse(pattern);
  }
}

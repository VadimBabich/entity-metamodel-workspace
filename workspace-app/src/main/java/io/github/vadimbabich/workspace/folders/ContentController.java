package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.contract.api.ContentApi;
import io.github.vadimbabich.workspace.contract.model.FileVersion;
import io.github.vadimbabich.workspace.contract.model.Item;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.store.StatedDigests;
import io.github.vadimbabich.workspace.store.Upload;
import io.github.vadimbabich.workspace.web.WireIdentifiers;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

// The contract gives raw bytes no schema, so no generated type gathers a file in memory: they are read from the request
// and written to the response themselves.
@RestController
class ContentController implements ContentApi {

  private final ItemService items;
  private final ItemWrites writes;
  private final FileUploads uploads;
  private final ContentDownloads downloads;
  private final ItemRepresentations representations;

  ContentController(
      ItemService items, ItemWrites writes, FileUploads uploads, ContentDownloads downloads,
      ItemRepresentations representations) {
    this.items = items;
    this.writes = writes;
    this.uploads = uploads;
    this.downloads = downloads;
    this.representations = representations;
  }

  @Override
  public Mono<Item> uploadFile(
      String folderId, String name, @Nullable String ifNoneMatch, @Nullable String contentDigest,
      @Nullable String reprDigest, ServerWebExchange exchange) {
    long storedFolderId = WireIdentifiers.storedIdOf(folderId);
    ItemName newName = new ItemName(name);
    boolean nameMustBeFree = ifNoneMatch != null;
    Upload upload = uploadIn(exchange.getRequest(), StatedDigests.of(contentDigest, reprDigest));

    return Caller.current()
        .flatMap(caller -> added(caller, storedFolderId, newName, upload, nameMustBeFree))
        .map(file -> representations.created(file, exchange));
  }

  @Override
  public Mono<FileVersion> replaceFileContent(
      String fileId, @Nullable String ifMatch, @Nullable String contentDigest,
      @Nullable String reprDigest, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);
    ServerHttpRequest request = exchange.getRequest();
    ContentPrecondition precondition = ContentPrecondition.statedIn(request.getHeaders());
    Upload upload = uploadIn(request, StatedDigests.of(contentDigest, reprDigest));

    return Caller.current()
        .flatMap(caller -> uploads.newVersion(caller, storedFileId, precondition, upload))
        .map(newVersion -> withItsTag(newVersion, exchange));
  }

  @Override
  public Mono<Void> getFileContent(
      String fileId, @Nullable String range, @Nullable String ifRange, @Nullable String ifNoneMatch,
      ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);

    return Caller.current()
        .flatMap(caller -> items.currentContentOf(caller, storedFileId))
        .flatMap(content -> downloads.sent(content, exchange));
  }

  @Override
  public Mono<Void> getVersionContent(
      String fileId, String versionId, @Nullable String range, @Nullable String ifRange,
      @Nullable String ifNoneMatch, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);
    long storedVersionId = WireIdentifiers.storedIdOf(versionId);

    return Caller.current()
        .flatMap(caller -> items.contentOf(caller, storedFileId, storedVersionId))
        .flatMap(content -> downloads.sent(content, exchange));
  }

  @Override
  public Mono<Void> getFileThumbnail(String fileId, @Nullable String ifNoneMatch, ServerWebExchange exchange) {
    long storedFileId = WireIdentifiers.storedIdOf(fileId);

    return Caller.current()
        .flatMap(caller -> items.thumbnailOf(caller, storedFileId))
        .flatMap(thumbnail -> downloads.sent(thumbnail, exchange));
  }

  private static FileVersion withItsTag(VersionEntry newVersion, ServerWebExchange exchange) {
    FileVersion fileVersion = VersionPages.fileVersionOf(newVersion);

    exchange.getResponse().getHeaders().setETag(ContentTags.tagOf(newVersion.version()));

    return fileVersion;
  }

  private Mono<ReadItem> added(
      Caller caller, long folderId, ItemName name, Upload upload, boolean nameMustBeFree) {
    if (nameMustBeFree) {
      return writes.uploadIfTheNameIsFree(caller, folderId, name, upload);
    }

    return writes.upload(caller, folderId, name, upload);
  }

  private static Upload uploadIn(ServerHttpRequest request, StatedDigests digests) {
    HttpHeaders headers = request.getHeaders();

    // RFC 9110, section 14.5: taking a part for the whole would replace a file by a piece of it.
    if (headers.containsHeader(HttpHeaders.CONTENT_RANGE)) {
      throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    }

    return new Upload(declaredLengthIn(headers), digests, request.getBody());
  }

  private static OptionalLong declaredLengthIn(HttpHeaders headers) {
    long contentLength = headers.getContentLength();

    if (contentLength < 0) {
      return OptionalLong.empty();
    }

    return OptionalLong.of(contentLength);
  }
}

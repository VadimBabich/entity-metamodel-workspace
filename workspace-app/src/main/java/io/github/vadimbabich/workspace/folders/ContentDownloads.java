package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.store.ByteSpan;
import io.github.vadimbabich.workspace.store.ContentStore;
import io.github.vadimbabich.workspace.store.StatedDigests;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

// The store is asked before a header is set, so a failure of the store is still answered as a problem.
@Component
class ContentDownloads {

  private static final Set<String> SHOWN_INLINE = Set.of(
      "image/png", "image/jpeg", "image/gif", "application/pdf", "text/plain");
  private static final String RUNS_NOTHING_AND_IS_NOT_FRAMED = "sandbox; frame-ancestors 'none'";
  private static final String REVALIDATED_BY_THE_CALLER_ALONE = "private, no-cache";

  private final ContentStore store;

  ContentDownloads(ContentStore store) {
    this.store = store;
  }

  Mono<Void> sent(ServedContent content, ServerWebExchange exchange) {
    ServerHttpRequest request = exchange.getRequest();
    ServerHttpResponse response = exchange.getResponse();
    String tag = ContentTags.tagOf(content.version());

    if (isHeldByTheCaller(tag, exchange)) {
      return response.setComplete();
    }

    if (HttpMethod.HEAD.equals(request.getMethod())) {
      describe(content, response);

      return response.setComplete();
    }

    Optional<HttpRange> range = rangeAskedFor(request.getHeaders(), tag);

    if (range.isEmpty()) {
      return store.inADownloadSlot(wholeSent(content, response));
    }

    return store.inADownloadSlot(partSent(content, range.get(), response));
  }

  // A Range is ignored: a thumbnail is small.
  Mono<Void> sent(ServedThumbnail thumbnail, ServerWebExchange exchange) {
    ServerHttpResponse response = exchange.getResponse();
    String tag = ContentTags.tagOf(thumbnail.versionId());

    if (isHeldByTheCaller(tag, exchange)) {
      return response.setComplete();
    }

    if (HttpMethod.HEAD.equals(exchange.getRequest().getMethod())) {
      describe(thumbnail, response);

      return response.setComplete();
    }

    return store.wholeOf(thumbnail.blob().storageKey())
        .flatMap(png -> sentFromMemory(thumbnail, png, response));
  }

  private static boolean isHeldByTheCaller(String tag, ServerWebExchange exchange) {
    HttpHeaders headers = exchange.getResponse().getHeaders();

    if (exchange.checkNotModified(tag)) {
      headers.setCacheControl(REVALIDATED_BY_THE_CALLER_ALONE);

      return true;
    }

    // The check has set it already, and a failure of the store must not carry it.
    headers.remove(HttpHeaders.ETAG);

    return false;
  }

  private static Mono<Void> sentFromMemory(ServedThumbnail thumbnail, byte[] png, ServerHttpResponse response) {
    DataBuffer body = response.bufferFactory().wrap(png);

    describe(thumbnail, response);
    response.getHeaders().setContentLength(png.length);

    return response.writeWith(Mono.just(body));
  }

  private Mono<Void> wholeSent(ServedContent content, ServerHttpResponse response) {
    return store.open(content.blob().storageKey())
        .flatMap(bytes -> {
          describe(content, response);

          return response.writeWith(buffersOf(bytes, response));
        });
  }

  private Mono<Void> partSent(ServedContent content, HttpRange range, ServerHttpResponse response) {
    long size = content.version().sizeBytes();
    long first = range.getRangeStart(size);

    if (first >= size) {
      return Mono.error(() -> pastTheEnd(size));
    }

    ByteSpan span = new ByteSpan(first, range.getRangeEnd(size));

    return store.open(content.blob().storageKey(), span)
        .flatMap(bytes -> {
          describe(content, response);
          describePart(span, size, response);

          return response.writeWith(buffersOf(bytes, response));
        });
  }

  private static Optional<HttpRange> rangeAskedFor(HttpHeaders requestHeaders, String currentTag) {
    String versionTheRangeIsFor = requestHeaders.getFirst(HttpHeaders.IF_RANGE);

    if (versionTheRangeIsFor != null && !versionTheRangeIsFor.equals(currentTag)) {
      return Optional.empty();
    }

    List<HttpRange> ranges = readableRangesIn(requestHeaders);

    if (ranges.size() != 1) {
      return Optional.empty();
    }

    return Optional.of(ranges.getFirst());
  }

  // RFC 9110, section 14.2: a Range that cannot be read is ignored.
  private static List<HttpRange> readableRangesIn(HttpHeaders requestHeaders) {
    try {
      return requestHeaders.getRange();
    } catch (IllegalArgumentException _) {
      return List.of();
    }
  }

  private static void describe(ServedContent content, ServerHttpResponse response) {
    HttpHeaders headers = response.getHeaders();
    String contentType = content.version().contentType();
    String sha256 = content.blob().sha256();

    if (contentType == null) {
      contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }

    headers.set(HttpHeaders.CONTENT_TYPE, contentType);
    headers.setContentLength(content.version().sizeBytes());
    headers.setContentDisposition(dispositionOf(contentType, content.fileName()));
    headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
    describeStoredBytes(headers, sha256, ContentTags.tagOf(content.version()));
  }

  private static void describe(ServedThumbnail thumbnail, ServerHttpResponse response) {
    HttpHeaders headers = response.getHeaders();

    headers.setContentType(MediaType.IMAGE_PNG);
    headers.setContentDisposition(ContentDisposition.inline().build());
    describeStoredBytes(headers, thumbnail.blob().sha256(), ContentTags.tagOf(thumbnail.versionId()));
  }

  private static void describeStoredBytes(HttpHeaders headers, @Nullable String sha256, String tag) {
    if (sha256 != null) {
      headers.set("Repr-Digest", StatedDigests.headerValueOf(sha256));
    }

    headers.setETag(tag);
    headers.setCacheControl(REVALIDATED_BY_THE_CALLER_ALONE);
    headers.set("Content-Security-Policy", RUNS_NOTHING_AND_IS_NOT_FRAMED);
  }

  private static void describePart(ByteSpan span, long size, ServerHttpResponse response) {
    response.setStatusCode(HttpStatus.PARTIAL_CONTENT);
    response.getHeaders().setContentLength(span.length());
    response.getHeaders().set(
        HttpHeaders.CONTENT_RANGE, "bytes " + span.first() + "-" + span.last() + "/" + size);
  }

  private static ContentDisposition dispositionOf(String contentType, String fileName) {
    ContentDisposition.Builder disposition = ContentDisposition.attachment();

    if (SHOWN_INLINE.contains(contentType)) {
      disposition = ContentDisposition.inline();
    }

    return disposition
        .filename(fileName, StandardCharsets.UTF_8)
        .build();
  }

  private static Flux<DataBuffer> buffersOf(Flux<ByteBuffer> bytes, ServerHttpResponse response) {
    DataBufferFactory buffers = response.bufferFactory();

    return bytes.map(buffers::wrap);
  }

  private static ProblemConditionException pastTheEnd(long size) {
    ProblemConditionException refusal = new ProblemConditionException(ProblemCondition.RANGE_NOT_SATISFIABLE);

    refusal.getHeaders().set(HttpHeaders.CONTENT_RANGE, "bytes */" + size);

    return refusal;
  }
}

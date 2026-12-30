package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.config.StorageQuotaExceededException;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.quotas.StorageQuotaService;
import io.github.vadimbabich.workspace.store.ContentUploads;
import io.github.vadimbabich.workspace.store.StoredContent;
import io.github.vadimbabich.workspace.store.Upload;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

// Check, take the bytes, then check again and record them. A failure in between may leave bytes no row names, never a
// row without bytes.
@Component
class FileUploads {

  private static final Logger LOG = LoggerFactory.getLogger(FileUploads.class);

  private final FileContentService files;
  private final StorageQuotaService quotas;
  private final ContentUploads uploads;

  FileUploads(FileContentService files, StorageQuotaService quotas, ContentUploads uploads) {
    this.files = files;
    this.quotas = quotas;
    this.uploads = uploads;
  }

  Mono<ReadItem> newFile(Caller caller, long folderId, ItemName name, Upload upload) {
    return files.admitFile(caller, folderId, name)
        .then(stored(caller, name.text(), upload))
        .flatMap(content -> recorded(content, stored -> files.addFile(caller, folderId, name, stored)));
  }

  Mono<VersionEntry> newVersion(Caller caller, long fileId, ContentPrecondition precondition, Upload upload) {
    return files.admitVersion(caller, fileId, precondition)
        .flatMap(fileName -> stored(caller, fileName, upload))
        .flatMap(content -> recorded(content, stored -> files.addVersion(caller, fileId, precondition, stored)));
  }

  private Mono<StoredContent> stored(Caller caller, String fileName, Upload upload) {
    return quotas.remainingFor(caller)
        .flatMap(remaining -> uploads.stored(caller.companyId(), fileName, upload, remaining));
  }

  private <T> Mono<T> recorded(StoredContent content, Function<StoredContent, Mono<T>> recording) {
    return recording.apply(content)
        .onErrorResume(FileUploads::isRefusal, refusal -> uploads.discard(content).then(Mono.error(refusal)))
        .doOnError(failure -> !isRefusal(failure), failure -> logLeftBehind(content, failure))
        .doOnCancel(() -> logAbandoned(content));
  }

  private static boolean isRefusal(Throwable failure) {
    return failure instanceof ProblemConditionException
        || failure instanceof NameTakenException
        || failure instanceof StorageQuotaExceededException;
  }

  // Not deleted: after a lost connection the row may have been committed all the same.
  private static void logLeftBehind(StoredContent content, Throwable failure) {
    LOG.atWarn()
        .addKeyValue("storageKey", content.storageKey())
        .addKeyValue("error.type", () -> failure.getClass().getName())
        .addKeyValue("error.message", failure::toString)
        .log("An upload was stored but its record failed; the bytes stay in the store");
  }

  private static void logAbandoned(StoredContent content) {
    LOG.atWarn()
        .addKeyValue("storageKey", content.storageKey())
        .log("An upload was cancelled while it was being recorded; its bytes may stay in the store");
  }
}

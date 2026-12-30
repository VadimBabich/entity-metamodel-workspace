package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import io.github.vadimbabich.workspace.config.StorageQuotaExceededException;
import io.github.vadimbabich.workspace.config.StorageQuotaExceededException.Scope;
import io.github.vadimbabich.workspace.identity.Caller;
import io.github.vadimbabich.workspace.quotas.RemainingStorage;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import io.github.vadimbabich.workspace.quotas.StorageQuotaService;
import io.github.vadimbabich.workspace.store.ContentUploads;
import io.github.vadimbabich.workspace.store.StatedDigests;
import io.github.vadimbabich.workspace.store.StoredContent;
import io.github.vadimbabich.workspace.store.Upload;
import io.github.vadimbabich.workspace.support.LogCapture;
import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("Stored bytes whose record fails")
class FileUploadsTest {

  private static final Caller CALLER = new Caller(1L, 7L, "sub-alice");
  private static final long FOLDER = 3L;
  private static final ItemName NAME = new ItemName("notes.txt");
  private static final Upload UPLOAD = new Upload(OptionalLong.empty(), StatedDigests.of(null, null), Flux.empty());

  private static final RemainingStorage REMAINING =
      new RemainingStorage(new Allowance(1_000, 0), new Allowance(1_000, 0));

  private final StoredContent content = mock(StoredContent.class);
  private final FileContentService files = mock(FileContentService.class);
  private final ContentUploads uploads = mock(ContentUploads.class);
  private final StorageQuotaService quotas = mock(StorageQuotaService.class);
  private final FileUploads fileUploads = new FileUploads(files, quotas, uploads);

  @BeforeEach
  void theBytesAreStored() {
    when(files.admitFile(CALLER, FOLDER, NAME)).thenReturn(Mono.empty());
    when(quotas.remainingFor(CALLER)).thenReturn(Mono.just(REMAINING));
    when(uploads.stored(CALLER.companyId(), NAME.text(), UPLOAD, REMAINING)).thenReturn(Mono.just(content));
    when(uploads.discard(content)).thenReturn(Mono.empty());
  }

  @Test
  void areDeletedAfterARefusal() {
    ProblemConditionException refusal = new ProblemConditionException(ProblemCondition.ITEM_NOT_FOUND);

    when(files.addFile(CALLER, FOLDER, NAME, content)).thenReturn(Mono.error(refusal));

    StepVerifier.create(fileUploads.newFile(CALLER, FOLDER, NAME, UPLOAD)).verifyErrorMatches(refusal::equals);

    verify(uploads).discard(content);
  }

  @Test
  @DisplayName("are deleted when the commit would pass a storage limit")
  void areDeletedWhenTheCommitWouldPassAStorageLimit() {
    StorageQuotaExceededException refusal =
        new StorageQuotaExceededException(Scope.COMPANY, 100, 90, OptionalLong.of(11), null);

    when(files.addFile(CALLER, FOLDER, NAME, content)).thenReturn(Mono.error(refusal));

    try (LogCapture log = LogCapture.open(FileUploads.class.getName(), Level.WARN)) {
      StepVerifier.create(fileUploads.newFile(CALLER, FOLDER, NAME, UPLOAD)).verifyErrorMatches(refusal::equals);

      assertThat(log.events()).isEmpty();
    }

    verify(uploads).discard(content);
  }

  @Test
  @DisplayName("stay when the client goes away while they are recorded, and the log names their key")
  void stayWhenTheClientGoesAwayWhileTheyAreRecorded() {
    when(content.storageKey()).thenReturn("1/some-key");
    when(files.addFile(CALLER, FOLDER, NAME, content)).thenReturn(Mono.never());

    try (LogCapture log = LogCapture.open(FileUploads.class.getName(), Level.WARN)) {
      Disposable uploadInProgress = fileUploads.newFile(CALLER, FOLDER, NAME, UPLOAD).subscribe();

      verify(files).addFile(CALLER, FOLDER, NAME, content);
      assertThat(log.events()).isEmpty();

      uploadInProgress.dispose();

      assertThat(log.events())
          .singleElement()
          .satisfies(warning -> assertThat(LogCapture.keyValueOf(warning, "storageKey")).isEqualTo("1/some-key"));
    }

    verify(uploads, never()).discard(any());
  }

  @Test
  @DisplayName("stay after a lost connection, since the row may have been committed, and the log names their key")
  void stayAfterALostConnection() {
    DataAccessResourceFailureException lostConnection = new DataAccessResourceFailureException("connection reset");

    when(content.storageKey()).thenReturn("1/some-key");
    when(files.addFile(CALLER, FOLDER, NAME, content)).thenReturn(Mono.error(lostConnection));

    try (LogCapture log = LogCapture.open(FileUploads.class.getName(), Level.WARN)) {
      StepVerifier.create(fileUploads.newFile(CALLER, FOLDER, NAME, UPLOAD)).verifyErrorMatches(lostConnection::equals);

      assertThat(log.events())
          .singleElement()
          .satisfies(warning -> assertThat(LogCapture.keyValueOf(warning, "storageKey")).isEqualTo("1/some-key"));
    }

    verify(uploads, never()).discard(any());
  }
}

package io.github.vadimbabich.workspace.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.audit.AuditQuery.Filters;
import io.github.vadimbabich.workspace.audit.AuditQuery.Order;
import io.github.vadimbabich.workspace.audit.AuditQuery.Position;
import io.github.vadimbabich.workspace.audit.AuditQuery.TransactionPosition;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.CursorSignature;
import io.github.vadimbabich.workspace.web.ListingProperties;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuditCursorsTest {

  private static final long COMPANY = 3;
  private static final long USER = 9;
  private static final int CONTRACT_MAXIMUM_LENGTH = 87;
  private static final byte FORMAT_VERSION = 1;
  private static final AuditQuery EVERYTHING = new AuditQuery(COMPANY, USER, Filters.NONE, Order.NEWEST_FIRST);
  private static final AuditQuery EVERYTHING_BY_TRANSACTION =
      new AuditQuery(COMPANY, USER, Filters.NONE, Order.TRANSACTION_NUMBER);
  private static final OwnAuditQuery OWN_RECORDS = new OwnAuditQuery(COMPANY, USER, "sub-alice", Filters.NONE);
  private static final Position LAST_READ = new Position(Instant.parse("2026-03-04T05:06:07.123456Z"), 42);

  private final CursorSignature signature =
      new CursorSignature(new ListingProperties("a-listing-cursor-key-of-at-least-thirty-two-bytes"));
  private final AuditCursors cursors = new AuditCursors(signature);

  @Test
  void aCursorLeadsBackToTheRecordItWasIssuedAfter() {
    String cursor = cursors.cursorAfter(EVERYTHING, LAST_READ);

    assertThat(cursors.positionOf(EVERYTHING, cursor)).isEqualTo(LAST_READ);
  }

  @Test
  void aCursorIsUrlSafeAndFitsTheContractsBound() {
    Position farthest = new Position(Instant.parse("9999-12-31T23:59:59.999999Z"), Long.MAX_VALUE);

    assertThat(cursors.cursorAfter(EVERYTHING, farthest))
        .matches("[A-Za-z0-9_-]+")
        .hasSize(CONTRACT_MAXIMUM_LENGTH);
  }

  @Test
  void aCursorWithAnyChangedByteIsInvalid() {
    byte[] signedBytes = Base64.getUrlDecoder().decode(cursors.cursorAfter(EVERYTHING, LAST_READ));

    for (int position = 0; position < signedBytes.length; position++) {
      byte[] changedBytes = signedBytes.clone();
      changedBytes[position] ^= 1;
      String changedCursor = Base64.getUrlEncoder().withoutPadding().encodeToString(changedBytes);

      expectRefusal(() -> cursors.positionOf(EVERYTHING, changedCursor), ProblemTypes.INVALID_CURSOR);
    }
  }

  @Test
  void aCursorReusedForAnotherQueryIsRefusedAsSuch() {
    String cursor = cursors.cursorAfter(EVERYTHING, LAST_READ);
    List<AuditQuery> otherQueries = List.of(
        new AuditQuery(COMPANY + 1, USER, Filters.NONE, Order.NEWEST_FIRST),
        new AuditQuery(COMPANY, USER + 1, Filters.NONE, Order.NEWEST_FIRST),
        new AuditQuery(COMPANY, USER, actorAndItem("sub-alice", null), Order.NEWEST_FIRST));

    for (AuditQuery otherQuery : otherQueries) {
      expectRefusal(() -> cursors.positionOf(otherQuery, cursor), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
    }
  }

  @Test
  void aFilterWhoseTextReadsLikeTwoFiltersIsAnotherQuery() {
    AuditQuery byTwoFilters = new AuditQuery(COMPANY, USER, actorAndItem("x", "5"), Order.NEWEST_FIRST);
    AuditQuery byOneFilter = new AuditQuery(COMPANY, USER, actorAndItem(null, "5;actor:1#x"), Order.NEWEST_FIRST);

    String cursor = cursors.cursorAfter(byTwoFilters, LAST_READ);

    expectRefusal(() -> cursors.positionOf(byOneFilter, cursor), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  void aCursorOfAnotherOrderIsRefusedAsSuch() {
    String newestFirst = cursorOf(FORMAT_VERSION, "audit-query|3|9|NEWEST_FIRST|");
    String oldestFirst = cursorOf(FORMAT_VERSION, "audit-query|3|9|OLDEST_FIRST|");

    assertThat(cursors.positionOf(EVERYTHING, newestFirst)).isEqualTo(new Position(Instant.EPOCH, 42));
    expectRefusal(() -> cursors.positionOf(EVERYTHING, oldestFirst), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, 1, Long.MAX_VALUE})
  void aCursorInTheOrderOfTransactionsLeadsBackToItsPlace(long number) {
    TransactionPosition place = new TransactionPosition(number, number);

    String cursor = cursors.cursorAfter(EVERYTHING_BY_TRANSACTION, place);

    assertThat(cursor).hasSize(CONTRACT_MAXIMUM_LENGTH);
    assertThat(cursors.transactionPositionOf(EVERYTHING_BY_TRANSACTION, cursor)).isEqualTo(place);
  }

  @Test
  void aCursorOfEitherOrderIsRefusedInTheOther() {
    String newestFirst = cursors.cursorAfter(EVERYTHING, LAST_READ);
    String byTransaction = cursors.cursorAfter(EVERYTHING_BY_TRANSACTION, new TransactionPosition(7, 42));

    expectRefusal(() -> cursors.transactionPositionOf(EVERYTHING_BY_TRANSACTION, newestFirst),
        ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(() -> cursors.positionOf(EVERYTHING, byTransaction), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  void aCursorOfOnesOwnRecordsLeadsBackToTheRecordItWasIssuedAfter() {
    String cursor = cursors.cursorAfter(OWN_RECORDS, LAST_READ);

    assertThat(cursor).hasSize(CONTRACT_MAXIMUM_LENGTH);
    assertThat(cursors.positionOf(OWN_RECORDS, cursor)).isEqualTo(LAST_READ);
  }

  @Test
  @DisplayName("a cursor of one's own records is refused in the company's, and the reverse")
  void aCursorOfOnesOwnRecordsAndOneOfTheCompanysAreNotExchanged() {
    String ownCursor = cursors.cursorAfter(OWN_RECORDS, LAST_READ);
    String companyCursor = cursors.cursorAfter(EVERYTHING, LAST_READ);

    expectRefusal(() -> cursors.positionOf(EVERYTHING, ownCursor), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
    expectRefusal(() -> cursors.positionOf(OWN_RECORDS, companyCursor), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
  }

  @Test
  void aCursorOfOnesOwnRecordsIsRefusedForAnotherUserCompanyOrFilter() {
    String cursor = cursors.cursorAfter(OWN_RECORDS, LAST_READ);
    List<OwnAuditQuery> otherQueries = List.of(
        new OwnAuditQuery(COMPANY + 1, USER, "sub-alice", Filters.NONE),
        new OwnAuditQuery(COMPANY, USER + 1, "sub-alice", Filters.NONE),
        new OwnAuditQuery(COMPANY, USER, "sub-alice", actorAndItem(null, "5")));

    for (OwnAuditQuery otherQuery : otherQueries) {
      expectRefusal(() -> cursors.positionOf(otherQuery, cursor), ProblemTypes.CURSOR_OF_ANOTHER_QUERY);
    }
  }

  @Test
  void aCursorOfALaterFormatIsInvalidEvenWhenItsSignatureHolds() {
    String laterFormat = cursorOf((byte) 2, "audit-query|3|9|NEWEST_FIRST|");

    expectRefusal(() -> cursors.positionOf(EVERYTHING, laterFormat), ProblemTypes.INVALID_CURSOR);
  }

  @Test
  void aCursorOfAFolderListingIsInvalid() {
    byte[] listingPayload = ByteBuffer.allocate(1 + Long.BYTES + 16)
        .put(FORMAT_VERSION)
        .putLong(42)
        .put(signature.bindingOf("listing-query|3|9|top-level|FOLDERS_FIRST_BY_NAME"))
        .array();
    String listingCursor = signature.signed(listingPayload);

    expectRefusal(() -> cursors.positionOf(EVERYTHING, listingCursor), ProblemTypes.INVALID_CURSOR);
  }

  private String cursorOf(byte formatVersion, String queryDescription) {
    byte[] payload = ByteBuffer.allocate(1 + 2 * Long.BYTES + 16)
        .put(formatVersion)
        .putLong(0)
        .putLong(42)
        .put(signature.bindingOf(queryDescription))
        .array();

    return signature.signed(payload);
  }

  private static Filters actorAndItem(@Nullable String actor, @Nullable String itemId) {
    return new Filters(itemId, actor, null, null, null, null, null);
  }

  private static void expectRefusal(ThrowingCallable decoding, String problemType) {
    assertThatThrownBy(decoding)
        .isInstanceOf(ProblemConditionException.class)
        .extracting(refusal -> ((ProblemConditionException) refusal).getBody().getType())
        .isEqualTo(URI.create(problemType));
  }
}

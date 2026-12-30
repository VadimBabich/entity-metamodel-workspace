package io.github.vadimbabich.workspace.folders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.folders.ListingScope.ChildrenOf;
import io.github.vadimbabich.workspace.folders.ListingScope.TopLevel;
import io.github.vadimbabich.workspace.query.ListingFilters;
import io.github.vadimbabich.workspace.query.ListingOrder;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.CursorSignature;
import io.github.vadimbabich.workspace.web.ListingProperties;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ListingCursorsTest {

  private static final String KEY = "a-listing-cursor-key-of-at-least-thirty-two-bytes";
  private static final String OTHER_KEY = "another-listing-cursor-key-of-thirty-two-bytes";
  private static final long COMPANY = 3;
  private static final long CALLER = 0x1234_5678_9AL;
  private static final long ANCHOR = 42;
  private static final int CONTRACT_MAXIMUM_LENGTH = 76;
  private static final int SIGNED_PAYLOAD_BYTES = 1 + Long.BYTES + 16;
  private static final ListingOrder BY_NAME = ListingOrder.NAME_ASCENDING;
  private static final ListingQuery CHILDREN = new ListingQuery(COMPANY, CALLER, new ChildrenOf(7), BY_NAME, ListingFilters.NONE);

  private final ListingCursors cursors = cursorsSignedWith(KEY);

  @Test
  void aCursorLeadsBackToTheItemItWasIssuedAfter() {
    String cursor = cursors.cursorAfter(CHILDREN, ANCHOR);

    assertThat(cursors.anchorOf(CHILDREN, cursor)).isEqualTo(ANCHOR);
  }

  @Test
  void aCursorIsUrlSafeAndFitsTheContractsBound() {
    String cursor = cursors.cursorAfter(CHILDREN, Long.MAX_VALUE);

    assertThat(cursor).matches("[A-Za-z0-9_-]+").hasSize(CONTRACT_MAXIMUM_LENGTH);
  }

  @Test
  void aDecodedCursorNamesNeitherTheCallerNorTheFolder() {
    byte[] decoded = Base64.getUrlDecoder().decode(cursors.cursorAfter(CHILDREN, ANCHOR));
    String decodedText = new String(decoded, StandardCharsets.ISO_8859_1);

    assertThat(decodedText)
        .doesNotContain(new String(callerBytes(), StandardCharsets.ISO_8859_1))
        .doesNotContain(Long.toString(CALLER))
        .doesNotContain("folder");
  }

  @Test
  void aCursorReusedForAnotherQueryIsRefusedAsSuch() {
    String cursor = cursors.cursorAfter(CHILDREN, ANCHOR);

    ListingQuery ofAnotherCaller =
        new ListingQuery(COMPANY, CALLER + 1, new ChildrenOf(7), BY_NAME, ListingFilters.NONE);
    ListingQuery ofAnotherCompany =
        new ListingQuery(COMPANY + 1, CALLER, new ChildrenOf(7), BY_NAME, ListingFilters.NONE);
    ListingQuery ofAnotherFolder =
        new ListingQuery(COMPANY, CALLER, new ChildrenOf(8), BY_NAME, ListingFilters.NONE);
    ListingQuery ofTheTopLevel =
        new ListingQuery(COMPANY, CALLER, new TopLevel(), BY_NAME, ListingFilters.NONE);
    ListingQuery inAnotherOrder =
        new ListingQuery(COMPANY, CALLER, new ChildrenOf(7), ListingOrder.SIZE_ASCENDING, ListingFilters.NONE);
    ListingQuery withAnotherFilter =
        new ListingQuery(COMPANY, CALLER, new ChildrenOf(7), BY_NAME, onlyFilesOfAtLeastTenBytes());

    expectRefusal(() -> cursors.anchorOf(ofAnotherCaller, cursor), "cursor-of-another-query");
    expectRefusal(() -> cursors.anchorOf(ofAnotherCompany, cursor), "cursor-of-another-query");
    expectRefusal(() -> cursors.anchorOf(ofAnotherFolder, cursor), "cursor-of-another-query");
    expectRefusal(() -> cursors.anchorOf(ofTheTopLevel, cursor), "cursor-of-another-query");
    expectRefusal(() -> cursors.anchorOf(inAnotherOrder, cursor), "cursor-of-another-query");
    expectRefusal(() -> cursors.anchorOf(withAnotherFilter, cursor), "cursor-of-another-query");
  }

  @Test
  void aTamperedCursorIsInvalid() {
    String cursor = cursors.cursorAfter(CHILDREN, ANCHOR);
    byte[] decoded = Base64.getUrlDecoder().decode(cursor);
    decoded[3] ^= 1;
    String tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(decoded);

    expectRefusal(() -> cursors.anchorOf(CHILDREN, tampered), "invalid-cursor");
  }

  @Test
  void aCursorOfAnUnknownVersionIsInvalidEvenWhenItsSignatureHolds() throws GeneralSecurityException {
    byte[] decoded = Base64.getUrlDecoder().decode(cursors.cursorAfter(CHILDREN, ANCHOR));
    byte[] laterVersionPayload = Arrays.copyOf(decoded, SIGNED_PAYLOAD_BYTES);
    laterVersionPayload[0] = 2;

    byte[] resigned = ByteBuffer.allocate(decoded.length)
        .put(laterVersionPayload)
        .put(signatureOf(laterVersionPayload))
        .array();
    String laterVersion = Base64.getUrlEncoder().withoutPadding().encodeToString(resigned);

    expectRefusal(() -> cursors.anchorOf(CHILDREN, laterVersion), "invalid-cursor");
  }

  @Test
  void aCursorSignedWithAnotherKeyIsInvalid() {
    ListingCursors afterRotation = cursorsSignedWith(OTHER_KEY);
    String cursorBeforeRotation = cursors.cursorAfter(CHILDREN, ANCHOR);

    expectRefusal(() -> afterRotation.anchorOf(CHILDREN, cursorBeforeRotation), "invalid-cursor");
  }

  @Test
  void textThatIsNotACursorIsInvalid() {
    for (String notACursor : new String[] {"", "not a cursor", "AAAA", "%%%%"}) {
      expectRefusal(() -> cursors.anchorOf(CHILDREN, notACursor), "invalid-cursor");
    }
  }

  @Test
  void aCursorIssuedForAnUnfilteredNameListingBeforeFiltersExistedIsStillAccepted() throws GeneralSecurityException {
    String bindingBeforeFilters = "listing-query|" + COMPANY + "|" + CALLER + "|children-of-7|FOLDERS_FIRST_BY_NAME";
    byte[] binding = Arrays.copyOf(signatureOf(bindingBeforeFilters.getBytes(StandardCharsets.UTF_8)), 16);
    byte[] payload = ByteBuffer.allocate(Byte.BYTES + Long.BYTES + binding.length)
        .put((byte) 1)
        .putLong(ANCHOR)
        .put(binding)
        .array();
    byte[] signedPayload = ByteBuffer.allocate(payload.length + 32)
        .put(payload)
        .put(signatureOf(payload))
        .array();
    String earlierCursor = Base64.getUrlEncoder().withoutPadding().encodeToString(signedPayload);

    assertThat(cursors.anchorOf(CHILDREN, earlierCursor)).isEqualTo(ANCHOR);
  }

  @Test
  void aMissingKeyIsRefusedAtStartUp() {
    assertThatThrownBy(() -> cursorsSignedWith(null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.listing.cursor-key");
  }

  @Test
  void aKeyOfExactlyThirtyTwoBytesIsAccepted() {
    String thirtyTwoBytes = "k".repeat(32);
    ListingCursors withTheShortestKey = cursorsSignedWith(thirtyTwoBytes);

    String cursor = withTheShortestKey.cursorAfter(CHILDREN, ANCHOR);

    assertThat(withTheShortestKey.anchorOf(CHILDREN, cursor)).isEqualTo(ANCHOR);
  }

  @Test
  void aKeyShorterThanThirtyTwoBytesIsRefusedAtStartUp() {
    assertThatThrownBy(() -> cursorsSignedWith("too-short-a-key"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("32 bytes");
  }

  private static ListingCursors cursorsSignedWith(@Nullable String key) {
    return new ListingCursors(new CursorSignature(new ListingProperties(key)));
  }

  private static void expectRefusal(ThrowingCallable decoding, String code) {
    assertThatThrownBy(decoding)
        .isInstanceOf(ProblemConditionException.class)
        .extracting(refusal -> ((ProblemConditionException) refusal).getBody().getType())
        .isEqualTo(URI.create(ProblemTypes.BASE + code));
  }

  private static byte[] signatureOf(byte[] payload) throws GeneralSecurityException {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));

    return mac.doFinal(payload);
  }

  private static byte[] callerBytes() {
    return ByteBuffer.allocate(Long.BYTES).putLong(CALLER).array();
  }

  private static ListingFilters onlyFilesOfAtLeastTenBytes() {
    return new ListingFilters(10L, null, null, null, null, null, List.of(), List.of(), List.of(), null, List.of());
  }
}

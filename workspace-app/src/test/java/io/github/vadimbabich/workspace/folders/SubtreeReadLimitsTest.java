package io.github.vadimbabich.workspace.folders;

import static io.github.vadimbabich.workspace.support.ProblemTypes.SUBTREE_READS_AT_CAPACITY;
import static io.github.vadimbabich.workspace.support.ProblemTypes.TOO_MANY_SUBTREE_READS;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

@DisplayName("Subtree reads are admitted one per caller and three per instance")
class SubtreeReadLimitsTest {

  private static final long ALICE = 1;
  private static final long BOB = 2;
  private static final long CAROL = 3;
  private static final long DAVE = 4;

  private final SubtreeReadLimits limits =
      new SubtreeReadLimits(new SubtreeProperties(1, 3, Duration.ofSeconds(7), Duration.ofMinutes(1)));

  @Test
  @DisplayName("a read is admitted and its result passed on")
  void aReadIsAdmittedAndItsResultPassedOn() {
    StepVerifier.create(limits.admitted(ALICE, Mono.just("page")))
        .expectNext("page")
        .verifyComplete();
  }

  @Test
  @DisplayName("a caller's second read at once answers 429 with Retry-After, and holds no slot")
  void aCallersSecondReadAtOnceIsRefused() {
    readInFlightOf(ALICE);

    StepVerifier.create(limits.admitted(ALICE, Mono.just("page")))
        .expectErrorSatisfies(refusal -> assertRefused(refusal, HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_SUBTREE_READS))
        .verify();
    StepVerifier.create(limits.admitted(BOB, Mono.just("page"))).expectNext("page").verifyComplete();
  }

  @Test
  @DisplayName("a fourth caller at once answers 503 with Retry-After, and keeps no caller slot")
  void aFourthCallerAtOnceIsRefused() {
    readInFlightOf(ALICE);
    readInFlightOf(BOB);
    Sinks.One<String> carolsRead = Sinks.one();
    limits.admitted(CAROL, carolsRead.asMono()).toFuture();

    StepVerifier.create(limits.admitted(DAVE, Mono.just("page")))
        .expectErrorSatisfies(
            refusal -> assertRefused(refusal, HttpStatus.SERVICE_UNAVAILABLE, SUBTREE_READS_AT_CAPACITY))
        .verify();

    carolsRead.tryEmitValue("page");

    StepVerifier.create(limits.admitted(DAVE, Mono.just("page"))).expectNext("page").verifyComplete();
  }

  @Test
  @DisplayName("a read that completes or fails frees its slot")
  void aReadThatEndsFreesItsSlot() {
    StepVerifier.create(limits.admitted(ALICE, Mono.just("page"))).expectNext("page").verifyComplete();
    StepVerifier.create(limits.admitted(ALICE, Mono.error(new IllegalStateException("failed")))).verifyError();

    StepVerifier.create(limits.admitted(ALICE, Mono.just("page"))).expectNext("page").verifyComplete();
  }

  @Test
  @DisplayName("a read its caller abandons keeps its slot until the read itself ends: the database runs it on")
  void aReadItsCallerAbandonsKeepsItsSlotUntilTheReadEnds() {
    Sinks.One<String> abandonedRead = Sinks.one();
    CompletableFuture<@Nullable String> abandoningCaller = limits.admitted(ALICE, abandonedRead.asMono()).toFuture();

    abandoningCaller.cancel(true);

    StepVerifier.create(limits.admitted(ALICE, Mono.just("page")))
        .expectErrorSatisfies(refusal -> assertRefused(refusal, HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_SUBTREE_READS))
        .verify();

    abandonedRead.tryEmitValue("page");

    StepVerifier.create(limits.admitted(ALICE, Mono.just("page"))).expectNext("page").verifyComplete();
  }

  @Test
  @DisplayName("a read the database never answers fails at its own timeout and frees its slot")
  void aReadTheDatabaseNeverAnswersFailsAtItsTimeoutAndFreesItsSlot() {
    SubtreeReadLimits shortTimeout = new SubtreeReadLimits(
        new SubtreeProperties(1, 3, Duration.ofSeconds(7), Duration.ofMillis(50)));

    StepVerifier.create(shortTimeout.admitted(ALICE, Mono.<String>never()))
        .expectError(TimeoutException.class)
        .verify(Duration.ofSeconds(5));

    StepVerifier.create(shortTimeout.admitted(ALICE, Mono.just("page"))).expectNext("page").verifyComplete();
  }

  @Test
  @DisplayName("with two reads allowed per caller, one ending frees one slot and the other stays counted")
  void withTwoReadsPerCallerOneEndingFreesOneSlot() {
    SubtreeReadLimits twoPerCaller = new SubtreeReadLimits(new SubtreeProperties(2, 3, Duration.ofSeconds(7), Duration.ofMinutes(1)));
    Sinks.One<String> firstRead = Sinks.one();
    twoPerCaller.admitted(ALICE, firstRead.asMono()).toFuture();
    twoPerCaller.admitted(ALICE, Mono.<String>never()).toFuture();

    firstRead.tryEmitValue("page");
    twoPerCaller.admitted(ALICE, Mono.<String>never()).toFuture();

    StepVerifier.create(twoPerCaller.admitted(ALICE, Mono.just("page")))
        .expectErrorSatisfies(refusal -> assertRefused(refusal, HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_SUBTREE_READS))
        .verify();
  }

  @Test
  @DisplayName("a caller whose reads have all ended is no longer remembered")
  void aCallerWhoseReadsHaveEndedIsNoLongerRemembered() {
    Sinks.One<String> alicesRead = Sinks.one();
    limits.admitted(ALICE, alicesRead.asMono()).toFuture();
    StepVerifier.create(limits.admitted(BOB, Mono.just("page"))).expectNext("page").verifyComplete();

    assertThat(limits.callersWithReadsInFlight()).isEqualTo(1);

    alicesRead.tryEmitValue("page");

    assertThat(limits.callersWithReadsInFlight()).isZero();
  }

  @Test
  @DisplayName("a read is counted when it is subscribed to, not when it is described")
  void aReadIsCountedWhenSubscribedTo() {
    Mono<String> described = limits.admitted(ALICE, Mono.never());

    StepVerifier.create(limits.admitted(ALICE, Mono.just("page"))).expectNext("page").verifyComplete();
    assertThat(described).isNotNull();
  }

  private void readInFlightOf(long appUserId) {
    limits.admitted(appUserId, Mono.<String>never()).toFuture();
  }

  private static void assertRefused(Throwable refusal, HttpStatus status, String problemType) {
    assertThat(refusal).isInstanceOf(ProblemConditionException.class);

    ProblemConditionException conditionRefusal = (ProblemConditionException) refusal;

    assertThat(conditionRefusal.getStatusCode()).isEqualTo(status);
    assertThat(String.valueOf(conditionRefusal.getBody().getType())).isEqualTo(problemType);
    assertThat(conditionRefusal.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("7");
  }
}

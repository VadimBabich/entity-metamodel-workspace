package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.config.StorageQuotaExceededException;
import io.github.vadimbabich.workspace.quotas.RemainingStorage;
import io.github.vadimbabich.workspace.quotas.RemainingStorage.Allowance;
import io.github.vadimbabich.workspace.support.ProblemTypes;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import io.netty.buffer.PooledByteBufAllocator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.NettyDataBuffer;
import org.springframework.core.io.buffer.NettyDataBufferFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

class ReceivedBytesTest {

  private static final int LIMIT = 10;
  private static final Duration IDLE = Duration.ofSeconds(30);
  private static final Duration TIME_LIMIT = Duration.ofMinutes(5);

  private final NettyDataBufferFactory buffers = new NettyDataBufferFactory(PooledByteBufAllocator.DEFAULT);
  private final List<NettyDataBuffer> received = new ArrayList<>();
  private final ReceivedBytes receivedBytes = new ReceivedBytes(LIMIT, remaining(Long.MAX_VALUE), IDLE, TIME_LIMIT);

  @Test
  void aFileOfExactlyTheLimitPasses() {
    StepVerifier.create(receivedBytes.passing(Flux.just(bufferOf(6), bufferOf(4))))
        .expectNextCount(2)
        .verifyComplete();

    assertThat(receivedBytes.size()).isEqualTo(LIMIT);
    expectEveryBufferReleased();
  }

  @Test
  @DisplayName("one byte over the limit ends the upload there, naming the limit")
  void oneByteOverTheLimitEndsTheUpload() {
    StepVerifier.create(receivedBytes.passing(Flux.just(bufferOf(6), bufferOf(5), bufferOf(1))))
        .expectNextCount(1)
        .expectErrorSatisfies(refusal -> {
          expectProblem(refusal, ProblemTypes.FILE_TOO_LARGE);
          assertThat(((ProblemConditionException) refusal).getBody().getProperties()).containsEntry("maxBytes", 10L);
        })
        .verify();
  }

  @Test
  @DisplayName("one byte over what may still be stored ends the upload there, naming no size")
  void oneByteOverTheRestEndsTheUpload() {
    ReceivedBytes withLittleLeft = new ReceivedBytes(LIMIT, remaining(LIMIT - 1), IDLE, TIME_LIMIT);

    StepVerifier.create(withLittleLeft.passing(Flux.just(bufferOf(6), bufferOf(3), bufferOf(1))))
        .expectNextCount(2)
        .expectErrorSatisfies(refusal -> assertThat(refusal)
            .isInstanceOfSatisfying(StorageQuotaExceededException.class,
                overQuota -> assertThat(overQuota.requestedBytes()).isEqualTo(OptionalLong.empty())))
        .verify();

    expectEveryBufferReleased();
  }

  @ParameterizedTest
  @ValueSource(longs = {LIMIT - 1, LIMIT})
  @DisplayName("a file over the file limit is too large, also when no more than that may still be stored")
  void aFileOverBothLimitsIsTooLarge(long remainingBytes) {
    ReceivedBytes overBothLimits = new ReceivedBytes(LIMIT, remaining(remainingBytes), IDLE, TIME_LIMIT);

    StepVerifier.create(overBothLimits.passing(Flux.just(bufferOf(LIMIT + 1))))
        .expectErrorSatisfies(refusal -> expectProblem(refusal, ProblemTypes.FILE_TOO_LARGE))
        .verify();
  }

  @Test
  void aSenderThatStandsStillIsGivenUp() {
    StepVerifier.withVirtualTime(() -> receivedBytes.passing(Flux.just(bufferOf(1)).concatWith(Flux.never())))
        .expectNextCount(1)
        .expectNoEvent(IDLE.minusMillis(1))
        .thenAwait(Duration.ofMillis(1))
        .expectErrorSatisfies(refusal -> expectProblem(refusal, ProblemTypes.UPLOAD_STALLED))
        .verify();
  }

  @Test
  void aSlowSenderIsNot() {
    StepVerifier.withVirtualTime(() -> receivedBytes.passing(aByteAtATime()))
        .thenAwait(IDLE.multipliedBy(LIMIT))
        .expectNextCount(LIMIT)
        .verifyComplete();
  }

  @Test
  void aSenderThatNeverStandsStillIsGivenUpAtTheTimeLimit() {
    ReceivedBytes endlessUpload = new ReceivedBytes(Long.MAX_VALUE, remaining(Long.MAX_VALUE), IDLE, TIME_LIMIT);

    StepVerifier.withVirtualTime(() -> endlessUpload.passing(aByteAtATimeWithoutEnd()))
        .thenAwait(TIME_LIMIT.minusMillis(1))
        .expectNextCount(10)
        .thenAwait(Duration.ofMillis(1))
        .expectErrorSatisfies(refusal -> expectProblem(refusal, ProblemTypes.UPLOAD_STALLED))
        .verify(Duration.ofSeconds(5));

    expectEveryBufferReleased();
  }

  @Test
  @DisplayName("a failure of the bytes is told apart from one of the store that wraps it")
  void aFailureOfTheBytesIsToldApart() {
    IllegalStateException ofTheStore = new IllegalStateException("wrapping");

    assertThat(receivedBytes.causeOf(ofTheStore)).isSameAs(ofTheStore);

    StepVerifier.create(receivedBytes.passing(Flux.just(bufferOf(LIMIT + 1)))).verifyError();

    expectProblem(receivedBytes.causeOf(ofTheStore), ProblemTypes.FILE_TOO_LARGE);
  }

  @Test
  @DisplayName("a second reading by the store's client does not hide the failure of the store that led to it")
  void aSecondReadingDoesNotHideTheFailureOfTheStore() {
    IllegalStateException ofTheStore = new IllegalStateException("unavailable");
    Sinks.Many<DataBuffer> readableOnce = Sinks.many().unicast().onBackpressureBuffer();
    Flux<ByteBuffer> passing = receivedBytes.passing(readableOnce.asFlux());

    readableOnce.tryEmitNext(bufferOf(1)).orThrow();

    StepVerifier.create(passing).expectNextCount(1).thenCancel().verify();
    StepVerifier.create(passing).verifyError(IOException.class);

    assertThat(receivedBytes.causeOf(ofTheStore)).isSameAs(ofTheStore);
  }

  @Test
  void aSecondReadingKeepsTheFailureOfTheFirst() {
    Flux<ByteBuffer> passing = receivedBytes.passing(Flux.just(bufferOf(LIMIT + 1)));

    StepVerifier.create(passing).verifyError(ProblemConditionException.class);
    StepVerifier.create(passing).verifyError();

    expectProblem(receivedBytes.causeOf(new IllegalStateException("wrapping")), ProblemTypes.FILE_TOO_LARGE);
  }

  // Called inside the virtual time, which an interval made before it would not follow.
  private Flux<DataBuffer> aByteAtATime() {
    return aByteAtATimeWithoutEnd().take(LIMIT);
  }

  private Flux<DataBuffer> aByteAtATimeWithoutEnd() {
    return Flux.interval(IDLE.minusSeconds(1)).map(_ -> bufferOf(1));
  }

  private void expectEveryBufferReleased() {
    assertThat(received).isNotEmpty().allSatisfy(buffer -> assertThat(buffer.isAllocated()).isFalse());
  }

  private static RemainingStorage remaining(long bytes) {
    return new RemainingStorage(new Allowance(Long.MAX_VALUE, 0), new Allowance(bytes, 0));
  }

  private static void expectProblem(Throwable refusal, String problemType) {
    assertThat(refusal).isInstanceOfSatisfying(ProblemConditionException.class,
        problem -> assertThat(problem.getBody().getType()).hasToString(problemType));
  }

  private DataBuffer bufferOf(int size) {
    NettyDataBuffer buffer = buffers.allocateBuffer(size);

    buffer.write(new byte[size]);
    received.add(buffer);

    return buffer;
  }
}

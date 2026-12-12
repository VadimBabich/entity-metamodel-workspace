package io.github.vadimbabich.workspace.web.error;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

final class LinesPerMinute {

  private static final long MINUTE_MILLIS = Duration.ofMinutes(1).toMillis();

  private final int share;
  private final Clock clock;
  private final AtomicReference<Minute> latestMinute = new AtomicReference<>(new Minute(0, 0));

  LinesPerMinute(int share, Clock clock) {
    this.share = share;
    this.clock = clock;
  }

  Admission admitOne() {
    long currentMinuteNumber = clock.millis() / MINUTE_MILLIS;

    Minute previousMinute = latestMinute.getAndUpdate(minute -> minute.withOneMoreLineAskedIn(currentMinuteNumber));
    Minute updatedMinute = previousMinute.withOneMoreLineAskedIn(currentMinuteNumber);

    boolean written = updatedMinute.linesAsked() <= share;
    int heldBackEarlier = heldBackWhenTheMinuteTurned(previousMinute, updatedMinute);

    return new Admission(written, heldBackEarlier);
  }

  private int heldBackWhenTheMinuteTurned(Minute previousMinute, Minute updatedMinute) {
    if (updatedMinute.number() == previousMinute.number()) {
      return 0;
    }

    return Math.max(0, previousMinute.linesAsked() - share);
  }

  record Admission(boolean written, int heldBackEarlier) {
  }

  private record Minute(long number, int linesAsked) {

    private Minute withOneMoreLineAskedIn(long minuteNumber) {
      if (minuteNumber > number) {
        return new Minute(minuteNumber, 1);
      }

      return new Minute(number, linesAsked + 1);
    }
  }
}

package io.github.vadimbabich.workspace.thumbnails;

import static io.github.vadimbabich.workspace.support.TestImages.decoded;
import static io.github.vadimbabich.workspace.support.TestImages.imageOf;
import static io.github.vadimbabich.workspace.support.TestImages.jpegWithATrailerThatReadsAsScans;
import static io.github.vadimbabich.workspace.support.TestImages.jpegWithMetadataThatReadsAsScans;
import static io.github.vadimbabich.workspace.support.TestImages.pngDeclaring;
import static io.github.vadimbabich.workspace.support.TestImages.progressiveGreyJpeg;
import static io.github.vadimbabich.workspace.support.TestImages.progressiveJpegRepeatingItsLastScan;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vadimbabich.workspace.thumbnails.ImageRefusedException.Reason;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@DisplayName("A thumbnail drawn by the JDK")
class JdkThumbnailsTest {

  private static final int EDGE = 256;
  private static final long MAX_PIXELS = 4_000_000;

  /** One quantization table whose 64 entries are all 1. */
  private static final String TABLES_ONLY_STREAM = "FFD8" + "FFDB004300"
      + "01010101010101010101010101010101" + "01010101010101010101010101010101"
      + "01010101010101010101010101010101" + "01010101010101010101010101010101" + "FFD9";

  private final JdkThumbnails thumbnails = new JdkThumbnails(propertiesWith(MAX_PIXELS));

  @ParameterizedTest
  @ValueSource(strings = {"png", "jpeg", "gif"})
  void fitsTheBoxAndKeepsTheProportions(String format) {
    Thumbnail thumbnail = thumbnails.drawnFrom(imageOf(format, 1200, 600));

    assertThat(thumbnail.width()).isEqualTo(EDGE);
    assertThat(thumbnail.height()).isEqualTo(EDGE / 2);
  }

  @Test
  @DisplayName("is a PNG of the stated size that shows what the image shows")
  void isAPngThatShowsWhatTheImageShows() {
    Thumbnail thumbnail = thumbnails.drawnFrom(imageOf("png", 1200, 600));
    BufferedImage picture = decoded(thumbnail.png());

    assertThat(picture.getWidth()).isEqualTo(thumbnail.width());
    assertThat(picture.getHeight()).isEqualTo(thumbnail.height());
    assertThat(new Color(picture.getRGB(10, 64))).isEqualTo(Color.RED);
    assertThat(new Color(picture.getRGB(245, 64))).isEqualTo(Color.BLUE);
  }

  @ParameterizedTest
  @CsvSource({"40, 30, 40, 30", "256, 256, 256, 256", "5000, 10, 256, 1", "10, 5000, 1, 256", "257, 100, 256, 100"})
  @DisplayName("never enlarges an image, and keeps a pixel of the shorter side")
  void neverEnlargesAndKeepsAPixelOfTheShorterSide(int width, int height, int thumbnailWidth, int thumbnailHeight) {
    Thumbnail thumbnail = thumbnails.drawnFrom(imageOf("png", width, height));

    assertThat(thumbnail.width()).isEqualTo(thumbnailWidth);
    assertThat(thumbnail.height()).isEqualTo(thumbnailHeight);
  }

  @Test
  @DisplayName("an image declaring more pixels than the limit is refused by its header, and is not decoded")
  void anImageDeclaringTooManyPixelsIsNotDecoded() {
    byte[] undecodablePng = pngDeclaring(20_000, 20_000);

    assertThatThrownBy(() -> thumbnails.drawnFrom(undecodablePng))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_PIXELS));
  }

  @ParameterizedTest
  @CsvSource({"65536, 1", "1, 65536"})
  @DisplayName("an image with a side longer than 65,535 pixels is refused by its header: a reader holds whole rows")
  void anImageWithTooLongASideIsNotDecoded(int width, int height) {
    byte[] undecodablePng = pngDeclaring(width, height);

    assertThatThrownBy(() -> thumbnails.drawnFrom(undecodablePng))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.SIDE_TOO_LONG));
  }

  @Test
  void aSideOfExactlyTheLongestIsDecoded() {
    byte[] undecodablePng = pngDeclaring(65_535, 1);

    assertThatThrownBy(() -> thumbnails.drawnFrom(undecodablePng))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.UNREADABLE));
  }

  @Test
  @DisplayName("a JPEG of more than 100 scans is refused before it is decoded: each scan is a pass over the image")
  void aJpegOfTooManyScansIsNotDecoded() {
    byte[] hundredAndOneScans = progressiveJpegRepeatingItsLastScan(95);

    assertThatThrownBy(() -> thumbnails.drawnFrom(hundredAndOneScans))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_SCANS));
  }

  @Test
  @DisplayName("bytes after the end of a JPEG that read as scans are not counted: a phone appends a film there")
  void bytesAfterTheEndOfAJpegAreNotScans() {
    Thumbnail thumbnail = thumbnails.drawnFrom(jpegWithATrailerThatReadsAsScans());

    assertThat(thumbnail.width()).isEqualTo(EDGE);
  }

  @Test
  void bytesInsideAJpegsMetadataAreNotScans() {
    Thumbnail thumbnail = thumbnails.drawnFrom(jpegWithMetadataThatReadsAsScans());

    assertThat(thumbnail.width()).isEqualTo(EDGE);
  }

  @Test
  void aJpegOfAHundredScansIsDrawn() {
    Thumbnail thumbnail = thumbnails.drawnFrom(progressiveJpegRepeatingItsLastScan(94));

    assertThat(thumbnail.width()).isEqualTo(64);
  }

  @Test
  @DisplayName("a reserved marker in a JPEG's scan data hides no scan after it: the decoder reads no length there")
  void aReservedMarkerHidesNoScans() {
    byte[] hundredAndOneScans = jpegWithAReservedMarkerBeforeRepeatedScans(95);

    assertThatThrownBy(() -> thumbnails.drawnFrom(hundredAndOneScans))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_SCANS));
  }

  @Test
  void aJpegOfAHundredScansWithAReservedMarkerIsDrawn() {
    Thumbnail thumbnail = thumbnails.drawnFrom(jpegWithAReservedMarkerBeforeRepeatedScans(94));

    assertThat(thumbnail.width()).isEqualTo(64);
  }

  @ParameterizedTest
  @ValueSource(strings = {"FFD8FFD9", TABLES_ONLY_STREAM})
  @DisplayName("a stream without an image before a JPEG hides none of its scans: the decoder steps over it")
  void aStreamWithoutAnImageHidesNoScans(String imagelessStream) {
    byte[] hundredScans = jpegBehind(imagelessStream, progressiveJpegRepeatingItsLastScan(94));
    byte[] hundredAndOneScans = jpegBehind(imagelessStream, progressiveJpegRepeatingItsLastScan(95));

    assertThat(thumbnails.drawnFrom(hundredScans).width()).isEqualTo(64);
    assertThatThrownBy(() -> thumbnails.drawnFrom(hundredAndOneScans))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_SCANS));
  }

  @Test
  @DisplayName("a progressive JPEG has a lower pixel limit of its own: its decoder keeps every coefficient in "
      + "memory outside the heap, whatever size it is decoded to")
  void aProgressiveJpegHasALowerLimitOfItsOwn() {
    ThumbnailProperties fewerPixelsWhenProgressive =
        new ThumbnailProperties(EDGE, MAX_PIXELS, 60 * 60, DataSize.ofMegabytes(25), 3, 20);
    JdkThumbnails strictWithProgressive = new JdkThumbnails(fewerPixelsWhenProgressive);

    assertThat(strictWithProgressive.drawnFrom(progressiveGreyJpeg(60, 60)).width()).isEqualTo(60);
    assertThat(strictWithProgressive.drawnFrom(imageOf("jpeg", 61, 60)).width()).isEqualTo(61);
    assertThatThrownBy(() -> strictWithProgressive.drawnFrom(progressiveGreyJpeg(61, 60)))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_PIXELS));

    byte[] behindTables = jpegBehind(TABLES_ONLY_STREAM, progressiveGreyJpeg(61, 60));

    assertThatThrownBy(() -> strictWithProgressive.drawnFrom(behindTables))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_PIXELS));
  }

  @Test
  @DisplayName("a drawing that exhausts the heap ends with a failure that may pass, not without an end")
  void aDrawingThatExhaustsTheHeapEndsWithAFailure() {
    JdkThumbnails outOfHeap = new JdkThumbnails(propertiesWith(MAX_PIXELS)) {
      @Override
      Thumbnail drawnFrom(byte[] imageBytes) {
        throw new OutOfMemoryError("Java heap space");
      }
    };

    StepVerifier.create(outOfHeap.of(imageOf("png", 40, 30)))
        .expectError(ThumbnailNotDrawnException.class)
        .verify(Duration.ofSeconds(5));
  }

  @Test
  @DisplayName("the limit counts pixels, not either side: exactly the limit is drawn, one row more is not")
  void exactlyTheLimitIsDrawnAndOneRowMoreIsNot() {
    JdkThumbnails strict = new JdkThumbnails(propertiesWith(300 * 200));

    assertThat(strict.drawnFrom(imageOf("png", 300, 200)).width()).isEqualTo(EDGE);
    assertThatThrownBy(() -> strict.drawnFrom(imageOf("png", 300, 201)))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.TOO_MANY_PIXELS));
  }

  @Test
  @DisplayName("a header within the limit over data that is not that image is refused as unreadable")
  void anImageThatCannotBeDecodedIsRefused() {
    byte[] undecodablePng = pngDeclaring(1000, 1000);

    assertThatThrownBy(() -> thumbnails.drawnFrom(undecodablePng))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.UNREADABLE));
  }

  @Test
  void aCutOffImageIsRefused() {
    byte[] png = imageOf("png", 1200, 600);
    byte[] firstHalf = Arrays.copyOf(png, png.length / 2);

    assertThatThrownBy(() -> thumbnails.drawnFrom(firstHalf))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.UNREADABLE));
  }

  @Test
  void bytesThatAreNoImageAreRefused() {
    byte[] text = "not an image".getBytes(StandardCharsets.UTF_8);

    assertThatThrownBy(() -> thumbnails.drawnFrom(text))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.UNREADABLE));
  }

  @ParameterizedTest
  @ValueSource(strings = {"bmp", "tiff"})
  @DisplayName("an image in a format the JDK reads but no thumbnail is promised for is refused")
  void aFormatOtherThanTheThreeIsRefused(String format) {
    byte[] otherFormat = imageOf(format, 100, 100);

    assertThatThrownBy(() -> thumbnails.drawnFrom(otherFormat))
        .isInstanceOfSatisfying(ImageRefusedException.class, refusal ->
            assertThat(refusal.reason()).isEqualTo(Reason.UNREADABLE));
  }

  @Test
  @DisplayName("is drawn on a thread that may block, never on the subscriber's")
  void isDrawnOnAThreadThatMayBlock() {
    AtomicReference<@Nullable String> drawingThread = new AtomicReference<>();
    Mono<Thumbnail> drawing = thumbnails.of(imageOf("png", 40, 30))
        .doOnNext(_ -> drawingThread.set(Thread.currentThread().getName()));

    StepVerifier.create(drawing).expectNextCount(1).verifyComplete();

    assertThat(drawingThread.get()).startsWith("boundedElastic");
  }

  @Test
  void aRefusalIsSignalledNotThrown() {
    StepVerifier.create(thumbnails.of(pngDeclaring(20_000, 20_000)))
        .verifyError(ImageRefusedException.class);
  }

  @Test
  @DisplayName("by default a thumbnail fits 256 pixels, and an image may have 50 million pixels and 25 MB")
  void theDefaultsAreStated() {
    ThumbnailProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.thumbnails", ThumbnailProperties.class);

    assertThat(unconfigured).isEqualTo(new ThumbnailProperties(256, 50_000_000, 16_000_000, DataSize.ofMegabytes(25), 3, 20));
  }

  @ParameterizedTest
  @CsvSource({
      "0, 1, 1, 1, 1, 1, edge", "1, 0, 1, 1, 1, 1, max-pixels", "1, 1, 0, 1, 1, 1, max-progressive-pixels",
      "1, 1, 1, 0, 1, 1, max-source-size", "1, 1, 1, 1, 0, 1, attempts", "1, 1, 1, 1, 1, 0, per-run",
      "1, 1, 1, 2147483648, 1, 1, max-source-size"})
  @DisplayName("a limit of nothing, or a source no array holds, is refused by name")
  void aLimitOfNothingIsRefused(
      int edge, long maxPixels, long maxProgressivePixels, long maxSourceBytes, int attempts, int perRun,
      String name) {
    DataSize maxSourceSize = DataSize.ofBytes(maxSourceBytes);

    assertThatThrownBy(
        () -> new ThumbnailProperties(edge, maxPixels, maxProgressivePixels, maxSourceSize, attempts, perRun))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.thumbnails." + name);
  }

  @Test
  void theSmallestLimitsAreTaken() {
    DataSize largestArray = DataSize.ofBytes(Integer.MAX_VALUE);

    assertThat(new ThumbnailProperties(1, 1, 1, DataSize.ofBytes(1), 1, 1).edge()).isEqualTo(1);
    assertThat(new ThumbnailProperties(1, 1, 1, largestArray, 1, 1).maxSourceSize()).isEqualTo(largestArray);
  }

  @Test
  @DisplayName("a drawing whose caller gave up waiting still counts as going on until it ends")
  void aDrawingWhoseCallerGaveUpStillGoesOn() throws InterruptedException {
    CountDownLatch begun = new CountDownLatch(1);
    CountDownLatch allowedToEnd = new CountDownLatch(1);
    JdkThumbnails drawingUntilAllowedToEnd = new JdkThumbnails(propertiesWith(MAX_PIXELS)) {

      @Override
      Thumbnail drawnFrom(byte[] imageBytes) {
        begun.countDown();
        awaitUninterruptibly(allowedToEnd);

        return super.drawnFrom(imageBytes);
      }
    };
    Mono<Thumbnail> givenUpAfterAMoment = drawingUntilAllowedToEnd.of(imageOf("png", 40, 30))
        .timeout(Duration.ofMillis(500));

    assertThat(drawingUntilAllowedToEnd.isDrawing()).isFalse();

    try {
      StepVerifier.create(givenUpAfterAMoment)
          .expectError(TimeoutException.class)
          .verify(Duration.ofSeconds(5));

      assertThat(begun.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(drawingUntilAllowedToEnd.isDrawing()).isTrue();
    } finally {
      allowedToEnd.countDown();
    }
  }

  @Test
  @DisplayName("once a drawing has ended, none goes on")
  void onceADrawingHasEndedNoneGoesOn() {
    StepVerifier.create(thumbnails.of(imageOf("png", 40, 30)))
        .expectNextCount(1)
        .verifyComplete();

    assertThat(thumbnails.isDrawing()).isFalse();
  }

  /** The restart interval makes the decoder skip the reserved marker instead of failing on it. */
  private static byte[] jpegWithAReservedMarkerBeforeRepeatedScans(int repeats) {
    byte[] jpeg = progressiveJpegRepeatingItsLastScan(repeats);
    byte[] restartIntervalOfOneBlock = {(byte) 0xFF, (byte) 0xDD, 0, 4, 0, 1};
    byte[] reservedMarkerBeforeALargeLength = {(byte) 0xFF, 0x02, (byte) 0xFF, (byte) 0xFF};
    int startMarkerLength = 2;
    int endMarkerLength = 2;
    int scanHeaderLength = 10;
    int firstRepeatedScan = jpeg.length - endMarkerLength - repeats * scanHeaderLength;
    ByteArrayOutputStream withReservedMarker = new ByteArrayOutputStream();

    withReservedMarker.write(jpeg, 0, startMarkerLength);
    withReservedMarker.writeBytes(restartIntervalOfOneBlock);
    withReservedMarker.write(jpeg, startMarkerLength, firstRepeatedScan - startMarkerLength);
    withReservedMarker.writeBytes(reservedMarkerBeforeALargeLength);
    withReservedMarker.write(jpeg, firstRepeatedScan, jpeg.length - firstRepeatedScan);

    return withReservedMarker.toByteArray();
  }

  private static byte[] jpegBehind(String imagelessStream, byte[] jpeg) {
    ByteArrayOutputStream bothStreams = new ByteArrayOutputStream();

    bothStreams.writeBytes(HexFormat.of().parseHex(imagelessStream));
    bothStreams.writeBytes(jpeg);

    return bothStreams.toByteArray();
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    boolean interrupted = false;

    while (latch.getCount() > 0) {
      try {
        latch.await();
      } catch (InterruptedException interruption) {
        interrupted = true;
      }
    }

    if (interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static ThumbnailProperties propertiesWith(long maxPixels) {
    return new ThumbnailProperties(EDGE, maxPixels, maxPixels, DataSize.ofMegabytes(25), 3, 20);
  }
}

package io.github.vadimbabich.workspace.thumbnails;

import io.github.vadimbabich.workspace.thumbnails.ImageRefusedException.Reason;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Draws thumbnails with the JDK's image readers, off the caller's thread. */
@Component
public class JdkThumbnails {

  // The JDK also reads BMP, WBMP and TIFF, but each reader is one more parser of hostile bytes.
  private static final Set<String> FORMATS_DRAWN = Set.of("png", "jpeg", "gif");
  private static final int FIRST_IMAGE = 0;
  private static final int LONGEST_SIDE_DRAWN = 65_535;
  private static final String JPEG = "jpeg";
  private static final int MOST_SCANS_DRAWN = 100;

  // Decoding at twice the thumbnail's size, then scaling, stays sharp for a fraction of the memory.
  private static final int DECODED_EDGES_PER_THUMBNAIL_EDGE = 2;

  private final ThumbnailProperties properties;
  private final AtomicInteger drawingsGoingOn = new AtomicInteger();

  JdkThumbnails(ThumbnailProperties properties) {
    this.properties = properties;
  }

  /** Signals {@link ImageRefusedException} for an image that gets none. */
  public Mono<Thumbnail> of(byte[] imageBytes) {
    return Mono.fromCallable(() -> drawnWithinTheHeap(imageBytes))
        .subscribeOn(Schedulers.boundedElastic());
  }

  /** Also true once the caller stopped waiting: a decode cannot be stopped from outside. */
  public boolean isDrawing() {
    return drawingsGoingOn.get() > 0;
  }

  private Thumbnail drawnWithinTheHeap(byte[] imageBytes) {
    drawingsGoingOn.incrementAndGet();

    try {
      return drawnFrom(imageBytes);
    } catch (OutOfMemoryError exhaustedHeap) {
      throw new ThumbnailNotDrawnException(exhaustedHeap);
    } finally {
      drawingsGoingOn.decrementAndGet();
    }
  }

  Thumbnail drawnFrom(byte[] imageBytes) {
    // Memory streams, not ImageIO's own: those spool to a temporary file.
    try (ImageInputStream source = new MemoryCacheImageInputStream(new ByteArrayInputStream(imageBytes))) {
      ImageReader reader = readerOf(source);

      try {
        long mostPixels = mostPixelsDrawnFrom(reader, imageBytes);

        reader.setInput(source, true, true);

        return drawnBy(reader, mostPixels);
      } finally {
        reader.dispose();
      }
    } catch (IOException | RuntimeException unreadable) {
      throw refusedBecauseOf(unreadable);
    }
  }

  private Thumbnail drawnBy(ImageReader reader, long mostPixels) throws IOException {
    int width = reader.getWidth(FIRST_IMAGE);
    int height = reader.getHeight(FIRST_IMAGE);

    // Checked before decoding: a few bytes can declare an image of gigabytes.
    if ((long) width * height > mostPixels) {
      throw new ImageRefusedException(Reason.TOO_MANY_PIXELS, null);
    }

    if (Math.max(width, height) > LONGEST_SIDE_DRAWN) {
      throw new ImageRefusedException(Reason.SIDE_TOO_LONG, null);
    }

    BufferedImage decoded = reader.read(FIRST_IMAGE, atReducedResolution(reader, width, height));
    BufferedImage scaled = scaledToFit(decoded, width, height);

    return new Thumbnail(pngOf(scaled), scaled.getWidth(), scaled.getHeight());
  }

  private ImageReadParam atReducedResolution(ImageReader reader, int width, int height) {
    int longerSide = Math.max(width, height);
    int pixelsPerDecodedPixel = Math.max(1, longerSide / (properties.edge() * DECODED_EDGES_PER_THUMBNAIL_EDGE));
    ImageReadParam everyNthPixel = reader.getDefaultReadParam();

    everyNthPixel.setSourceSubsampling(pixelsPerDecodedPixel, pixelsPerDecodedPixel, 0, 0);

    return everyNthPixel;
  }

  private BufferedImage scaledToFit(BufferedImage decoded, int sourceWidth, int sourceHeight) {
    int longerSide = Math.max(sourceWidth, sourceHeight);
    int thumbnailWidth = sideScaledTo(sourceWidth, longerSide);
    int thumbnailHeight = sideScaledTo(sourceHeight, longerSide);
    BufferedImage scaled = new BufferedImage(thumbnailWidth, thumbnailHeight, BufferedImage.TYPE_INT_ARGB);
    Graphics2D brush = scaled.createGraphics();

    try {
      brush.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      brush.drawImage(decoded, 0, 0, thumbnailWidth, thumbnailHeight, null);
    } finally {
      brush.dispose();
    }

    return scaled;
  }

  private int sideScaledTo(int side, int longerSide) {
    if (longerSide <= properties.edge()) {
      return side;
    }

    long scaledSide = Math.round((double) side * properties.edge() / longerSide);

    return (int) Math.max(1, scaledSide);
  }

  private long mostPixelsDrawnFrom(ImageReader reader, byte[] imageBytes) {
    if (!JPEG.equals(formatOf(reader))) {
      return properties.maxPixels();
    }

    JpegScans scans = JpegScans.in(imageBytes);

    if (scans.count() > MOST_SCANS_DRAWN) {
      throw new ImageRefusedException(Reason.TOO_MANY_SCANS, null);
    }

    if (scans.progressive()) {
      return Math.min(properties.maxPixels(), properties.maxProgressivePixels());
    }

    return properties.maxPixels();
  }

  private static ImageReader readerOf(ImageInputStream source) {
    Iterator<ImageReader> readers = ImageIO.getImageReaders(source);

    while (readers.hasNext()) {
      ImageReader reader = readers.next();

      if (FORMATS_DRAWN.contains(formatOf(reader))) {
        return reader;
      }
    }

    throw new ImageRefusedException(Reason.UNREADABLE, null);
  }

  private static String formatOf(ImageReader reader) {
    try {
      return reader.getFormatName().toLowerCase(Locale.ROOT);
    } catch (IOException unknownFormat) {
      throw new ImageRefusedException(Reason.UNREADABLE, unknownFormat);
    }
  }

  private static byte[] pngOf(BufferedImage picture) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    ImageWriter writer = ImageIO.getImageWritersByFormatName("png").next();

    try (ImageOutputStream target = new MemoryCacheImageOutputStream(bytes)) {
      writer.setOutput(target);
      writer.write(picture);
    } finally {
      writer.dispose();
    }

    return bytes.toByteArray();
  }

  // On hostile bytes a reader throws whatever its parser does, so every failure is the image's.
  private static ImageRefusedException refusedBecauseOf(Exception failure) {
    if (failure instanceof ImageRefusedException refusal) {
      return refusal;
    }

    return new ImageRefusedException(Reason.UNREADABLE, failure);
  }
}

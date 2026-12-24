package io.github.vadimbabich.workspace.support;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

public final class TestImages {

  private static final int PNG_HEADER_CHUNK_TYPE = 12;
  private static final int PNG_WIDTH = 16;
  private static final int PNG_HEADER_CHECKSUM = 29;
  private static final int JPEG_GREY_SCAN_HEADER_LENGTH = 10;
  private static final int JPEG_END_MARKER_LENGTH = 2;
  private static final int JPEG_START_MARKER_LENGTH = 2;

  private TestImages() {
  }

  /** Two colours, so that a scaled copy can be told from a blank one. */
  public static byte[] imageOf(String format, int width, int height) {
    BufferedImage picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    Graphics2D brush = picture.createGraphics();

    brush.setColor(Color.RED);
    brush.fillRect(0, 0, width / 2, height);
    brush.setColor(Color.BLUE);
    brush.fillRect(width / 2, 0, width - width / 2, height);
    brush.dispose();

    return encoded(picture, format);
  }

  /** The header states another size than the pixels: reading it succeeds, decoding cannot. */
  public static byte[] pngDeclaring(int width, int height) {
    byte[] png = imageOf("png", 4, 4);
    ByteBuffer header = ByteBuffer.wrap(png);

    header.putInt(PNG_WIDTH, width);
    header.putInt(PNG_WIDTH + Integer.BYTES, height);

    CRC32 checksum = new CRC32();
    checksum.update(png, PNG_HEADER_CHUNK_TYPE, PNG_HEADER_CHECKSUM - PNG_HEADER_CHUNK_TYPE);
    header.putInt(PNG_HEADER_CHECKSUM, (int) checksum.getValue());

    return png;
  }

  /**
   * Repeats the last scan: ten more bytes for the file, one more pass over the image for a decoder. The JDK's
   * progressive grey JPEG has six scans of its own.
   */
  public static byte[] progressiveJpegRepeatingItsLastScan(int repeats) {
    byte[] jpeg = progressiveGreyJpeg(64, 64);
    int lastScan = lastScanHeaderIn(jpeg);
    int endOfImage = jpeg.length - JPEG_END_MARKER_LENGTH;
    ByteArrayOutputStream repeated = new ByteArrayOutputStream();

    repeated.write(jpeg, 0, endOfImage);

    for (int repeat = 0; repeat < repeats; repeat++) {
      repeated.write(jpeg, lastScan, JPEG_GREY_SCAN_HEADER_LENGTH);
    }

    repeated.write(jpeg, endOfImage, JPEG_END_MARKER_LENGTH);

    return repeated.toByteArray();
  }

  /** Ends in 200 foreign pairs that read as scans, as a phone appends a film. */
  public static byte[] jpegWithATrailerThatReadsAsScans() {
    ByteArrayOutputStream withTrailer = new ByteArrayOutputStream();

    withTrailer.writeBytes(imageOf("jpeg", 1200, 600));
    withTrailer.writeBytes(pairsThatReadAsScans());

    return withTrailer.toByteArray();
  }

  /** Holds 200 pairs that read as scans in an application segment. */
  public static byte[] jpegWithMetadataThatReadsAsScans() {
    byte[] jpeg = imageOf("jpeg", 1200, 600);
    byte[] metadata = pairsThatReadAsScans();
    int segmentLength = metadata.length + 2;
    ByteArrayOutputStream withMetadata = new ByteArrayOutputStream();

    withMetadata.write(jpeg, 0, JPEG_START_MARKER_LENGTH);
    withMetadata.write(0xFF);
    withMetadata.write(0xE5);
    withMetadata.write(segmentLength >> 8);
    withMetadata.write(segmentLength & 0xFF);
    withMetadata.writeBytes(metadata);
    withMetadata.write(jpeg, JPEG_START_MARKER_LENGTH, jpeg.length - JPEG_START_MARKER_LENGTH);

    return withMetadata.toByteArray();
  }

  private static byte[] pairsThatReadAsScans() {
    byte[] pairs = new byte[400];

    for (int position = 0; position < pairs.length; position += 2) {
      pairs[position] = (byte) 0xFF;
      pairs[position + 1] = (byte) 0xDA;
    }

    return pairs;
  }

  public static byte[] progressiveGreyJpeg(int width, int height) {
    BufferedImage picture = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
    ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    ImageWriteParam inSeveralScans = writer.getDefaultWriteParam();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    inSeveralScans.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);

    try (ImageOutputStream target = new MemoryCacheImageOutputStream(bytes)) {
      writer.setOutput(target);
      writer.write(null, new IIOImage(picture, null, null), inSeveralScans);
    } catch (IOException unwritable) {
      throw new UncheckedIOException(unwritable);
    } finally {
      writer.dispose();
    }

    return bytes.toByteArray();
  }

  private static int lastScanHeaderIn(byte[] jpeg) {
    for (int position = jpeg.length - 2; position >= 0; position--) {
      if ((jpeg[position] & 0xFF) == 0xFF && (jpeg[position + 1] & 0xFF) == 0xDA) {
        return position;
      }
    }

    throw new IllegalStateException("the JPEG has no scan");
  }

  public static BufferedImage decoded(byte[] imageBytes) {
    try {
      return ImageIO.read(new ByteArrayInputStream(imageBytes));
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }

  private static byte[] encoded(BufferedImage picture, String format) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    try {
      if (!ImageIO.write(picture, format, bytes)) {
        throw new IllegalArgumentException("the JDK writes no " + format);
      }
    } catch (IOException unwritable) {
      throw new UncheckedIOException(unwritable);
    }

    return bytes.toByteArray();
  }
}

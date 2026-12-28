package io.github.vadimbabich.workspace.thumbnails;

import java.util.Set;

record JpegScans(int count, boolean progressive) {

  private static final int MARKER_PREFIX = 0xFF;
  private static final int FIRST_FRAME = 0xC0;
  private static final int START_OF_SCAN = 0xDA;
  private static final int START_OF_IMAGE = 0xD8;
  private static final int END_OF_IMAGE = 0xD9;
  private static final int FIRST_RESTART = 0xD0;
  private static final int LAST_RESTART = 0xD7;
  private static final Set<Integer> PROGRESSIVE_FRAMES = Set.of(0xC2, 0xC6, 0xCA, 0xCE);
  private static final int NO_MARKER = -1;
  private static final int MARKER_LENGTH = 2;

  static JpegScans in(byte[] jpegBytes) {
    int scans = 0;
    boolean progressive = false;
    int position = 0;

    while (position + 1 < jpegBytes.length) {
      int marker = markerAt(jpegBytes, position);

      // The decoder steps over a stream of tables alone, or of nothing, and draws the image behind it.
      if (marker == END_OF_IMAGE && scans > 0) {
        break;
      }

      if (marker == START_OF_SCAN) {
        scans++;
      }

      if (PROGRESSIVE_FRAMES.contains(marker)) {
        progressive = true;
      }

      position += lengthOfWhatStartsAt(jpegBytes, position, marker);
    }

    return new JpegScans(scans, progressive);
  }

  private static int markerAt(byte[] jpegBytes, int position) {
    if ((jpegBytes[position] & 0xFF) != MARKER_PREFIX) {
      return NO_MARKER;
    }

    return jpegBytes[position + 1] & 0xFF;
  }

  private static int lengthOfWhatStartsAt(byte[] jpegBytes, int position, int marker) {
    if (marker == NO_MARKER || marker == MARKER_PREFIX) {
      return 1;
    }

    if (!isFollowedByALength(marker) || position + 3 >= jpegBytes.length) {
      return MARKER_LENGTH;
    }

    int declaredLength = (jpegBytes[position + 2] & 0xFF) << 8 | jpegBytes[position + 3] & 0xFF;

    return MARKER_LENGTH + declaredLength;
  }

  private static boolean isFollowedByALength(int marker) {
    // The decoder steps over a reserved marker in scan data without reading a length, on to the scans after it.
    boolean stuffedOrReserved = marker < FIRST_FRAME;
    boolean restart = marker >= FIRST_RESTART && marker <= LAST_RESTART;
    boolean startOrEndOfImage = marker == START_OF_IMAGE || marker == END_OF_IMAGE;

    return !stuffedOrReserved && !restart && !startOrEndOfImage;
  }
}

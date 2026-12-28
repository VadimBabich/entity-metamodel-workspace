package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.contract.model.MediaKind;
import java.util.List;
import java.util.regex.Pattern;
import org.apache.tika.Tika;
import org.apache.tika.mime.MediaType;

/** What a file holds, as its first bytes say; the name only tells apart formats that begin alike. */
public record DetectedType(String contentType, MediaKind mediaKind) {

  static final int BYTES_LOOKED_AT = 8 * 1024;

  private static final Tika DETECTOR = new Tika();

  // Tika reads a name as a URI and would lose an extension that follows one of these characters.
  private static final Pattern URI_DELIMITER_BEFORE_EXTENSION = Pattern.compile("[#?:](?=.*\\.)");

  private static final List<String> DOCUMENT_TYPES = List.of(
      "application/pdf",
      "application/rtf",
      "application/msword",
      "application/vnd.ms-excel",
      "application/vnd.ms-powerpoint",
      "application/vnd.ms-word",
      "application/vnd.oasis.opendocument.",
      "application/vnd.openxmlformats-officedocument.");

  static DetectedType of(byte[] firstBytes, String fileName) {
    String nameKeepingExtension = URI_DELIMITER_BEFORE_EXTENSION.matcher(fileName).replaceAll("_");
    MediaType detectedType = MediaType.parse(DETECTOR.detect(firstBytes, nameKeepingExtension));
    String contentType = detectedType.getBaseType().toString();

    return new DetectedType(contentType, kindOf(contentType));
  }

  static MediaKind kindOf(String contentType) {
    String topLevelType = contentType.substring(0, contentType.indexOf('/'));

    return switch (topLevelType) {
      case "audio" -> MediaKind.AUDIO;
      case "image" -> MediaKind.IMAGE;
      case "text" -> MediaKind.TEXT;
      case "video" -> MediaKind.VIDEO;
      default -> documentOrOther(contentType);
    };
  }

  private static MediaKind documentOrOther(String contentType) {
    for (String documentType : DOCUMENT_TYPES) {
      if (contentType.startsWith(documentType)) {
        return MediaKind.DOCUMENT;
      }
    }

    return MediaKind.OTHER;
  }
}

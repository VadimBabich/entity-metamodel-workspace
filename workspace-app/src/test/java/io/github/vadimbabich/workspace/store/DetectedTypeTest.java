package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vadimbabich.workspace.contract.model.MediaKind;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DetectedTypeTest {

  private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
  private static final byte[] ZIP = HexFormat.of().parseHex("504b0304140000000800");

  @Test
  void theBytesDecideAgainstTheName() {
    assertThat(DetectedType.of(PNG, "invoice.pdf")).isEqualTo(new DetectedType("image/png", MediaKind.IMAGE));
    assertThat(DetectedType.of(textBytes("%PDF-1.7\n"), "photo.png"))
        .isEqualTo(new DetectedType("application/pdf", MediaKind.DOCUMENT));
    assertThat(DetectedType.of(textBytes("<html><script>alert(1)</script></html>"), "notes.txt").contentType())
        .isNotEqualTo("text/plain");
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "report.docx", "report#1.docx", "what?.docx", "a:b.docx", "v1.2#3.docx", "report #1.docx", "100%.docx",
      "report.docx#1", "report.docx?"})
  void theNameTellsAnOfficeFileFromAZip(String fileName) {
    assertThat(DetectedType.of(ZIP, fileName)).isEqualTo(new DetectedType(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", MediaKind.DOCUMENT));
  }

  @Test
  void aZipNamedAsOneStaysAZip() {
    assertThat(DetectedType.of(ZIP, "archive.zip")).isEqualTo(new DetectedType("application/zip", MediaKind.OTHER));
  }

  @Test
  void plainTextAndUnknownBytesAreRecognised() {
    assertThat(DetectedType.of(textBytes("Meeting at noon"), "notes.txt"))
        .isEqualTo(new DetectedType("text/plain", MediaKind.TEXT));
    assertThat(DetectedType.of(new byte[] {0, 1, 2, 3, (byte) 0xFE}, "blob"))
        .isEqualTo(new DetectedType("application/octet-stream", MediaKind.OTHER));
  }

  @ParameterizedTest
  @CsvSource({
      "audio/mpeg, AUDIO", "video/mp4, VIDEO", "image/svg+xml, IMAGE", "text/csv, TEXT", "application/pdf, DOCUMENT",
      "application/msword, DOCUMENT", "application/rtf, DOCUMENT", "application/vnd.ms-excel, DOCUMENT",
      "application/vnd.ms-powerpoint, DOCUMENT", "application/vnd.oasis.opendocument.text, DOCUMENT",
      "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet, DOCUMENT", "application/json, OTHER",
      "application/zip, OTHER"})
  void everyTypeHasAMediaKind(String contentType, MediaKind expectedKind) {
    assertThat(DetectedType.kindOf(contentType)).isEqualTo(expectedKind);
  }

  private static byte[] textBytes(String text) {
    return text.getBytes(StandardCharsets.US_ASCII);
  }
}

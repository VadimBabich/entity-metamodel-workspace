package io.github.vadimbabich.workspace.web;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strong entity tags computed from the JSON a representation is written as, with the mapper that writes responses:
 * the tag changes exactly when the bytes the caller receives change.
 */
@Component
public class RepresentationTags {

  private static final String DIGEST_ALGORITHM = "SHA-256";
  private static final int TAG_BYTES = 16;

  private final JsonMapper json;

  RepresentationTags(JsonMapper json) {
    this.json = json;
  }

  public String strongTagOf(Object representation) {
    byte[] writtenRepresentation = json.writeValueAsBytes(representation);

    byte[] fullDigest = digestOf(writtenRepresentation);
    byte[] shortenedDigest = Arrays.copyOf(fullDigest, TAG_BYTES);
    String opaqueTag = Base64.getUrlEncoder().withoutPadding().encodeToString(shortenedDigest);

    return "\"" + opaqueTag + "\"";
  }

  private static byte[] digestOf(byte[] writtenRepresentation) {
    try {
      return MessageDigest.getInstance(DIGEST_ALGORITHM).digest(writtenRepresentation);
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(DIGEST_ALGORITHM + " is unavailable", unavailable);
    }
  }
}

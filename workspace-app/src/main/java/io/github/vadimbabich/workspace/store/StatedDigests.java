package io.github.vadimbabich.workspace.store;

import io.github.vadimbabich.workspace.web.error.ProblemCondition;
import io.github.vadimbabich.workspace.web.error.ProblemConditionException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The SHA-256 digests a request states in the headers of RFC 9530, in hexadecimal. */
public record StatedDigests(List<String> sha256) {

  private static final String ALGORITHM = "sha-256";
  private static final Pattern STATED_SHA_256 = Pattern.compile("sha-256=:([A-Za-z0-9+/]{43}=):");

  public StatedDigests {
    sha256 = List.copyOf(sha256);
  }

  /** Refuses a SHA-256 it cannot read: ignoring it would accept bytes the client asked to be checked. */
  public static StatedDigests of(@Nullable String contentDigest, @Nullable String reprDigest) {
    List<String> statedDigests = new ArrayList<>();

    addDigestsIn(contentDigest, statedDigests);
    addDigestsIn(reprDigest, statedDigests);

    return new StatedDigests(statedDigests);
  }

  public static String headerValueOf(String hexadecimalSha256) {
    byte[] digestBytes = HexFormat.of().parseHex(hexadecimalSha256);
    String encodedDigest = Base64.getEncoder().encodeToString(digestBytes);

    return ALGORITHM + "=:" + encodedDigest + ":";
  }

  boolean agreeWith(String receivedSha256) {
    for (String statedDigest : sha256) {
      if (!statedDigest.equals(receivedSha256)) {
        return false;
      }
    }

    return true;
  }

  private static void addDigestsIn(@Nullable String header, List<String> statedDigests) {
    if (header == null) {
      return;
    }

    for (String entry : header.split(",")) {
      String digest = entry.strip();

      if (isSha256(digest)) {
        statedDigests.add(hexadecimalOf(digest));
      }
    }
  }

  private static boolean isSha256(String digest) {
    return digest.equals(ALGORITHM) || digest.startsWith(ALGORITHM + "=");
  }

  private static String hexadecimalOf(String digest) {
    Matcher statedSha256 = STATED_SHA_256.matcher(digest);

    if (!statedSha256.matches()) {
      throw new ProblemConditionException(ProblemCondition.INVALID_REQUEST);
    }

    byte[] digestBytes = Base64.getDecoder().decode(statedSha256.group(1));

    return HexFormat.of().formatHex(digestBytes);
  }
}

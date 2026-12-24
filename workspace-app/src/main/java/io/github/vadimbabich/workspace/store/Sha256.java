package io.github.vadimbabich.workspace.store;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The digest of stored objects, as lower-case hex. */
public final class Sha256 {

  private Sha256() {
  }

  public static String hexOf(byte[] bytes) {
    MessageDigest digest = newDigest();

    digest.update(bytes);

    return hexOf(digest);
  }

  static MessageDigest newDigest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException absence) {
      throw new IllegalStateException("every Java platform has SHA-256", absence);
    }
  }

  static String hexOf(MessageDigest digest) {
    return HexFormat.of().formatHex(digest.digest());
  }
}

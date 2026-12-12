package io.github.vadimbabich.workspace.web.error;

final class LogValues {

  private static final int LOGGED_TEXT_MAX_LENGTH = 1_000;

  private LogValues() {
  }

  static String shortened(String loggedText) {
    if (loggedText.length() <= LOGGED_TEXT_MAX_LENGTH) {
      return loggedText;
    }

    return loggedText.substring(0, LOGGED_TEXT_MAX_LENGTH);
  }
}

package io.github.vadimbabich.workspace.store;

// Foreign objects are those the application did not make; they are left.
record SweepReport(int deletedObjects, int foreignObjects, int abortedUploads, int rowsWithoutTheirBytes) {

  static final SweepReport NOTHING = new SweepReport(0, 0, 0, 0);

  SweepReport plus(SweepReport other) {
    return new SweepReport(
        deletedObjects + other.deletedObjects,
        foreignObjects + other.foreignObjects,
        abortedUploads + other.abortedUploads,
        rowsWithoutTheirBytes + other.rowsWithoutTheirBytes);
  }
}

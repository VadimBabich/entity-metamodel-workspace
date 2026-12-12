package io.github.vadimbabich.workspace.folders;

@FunctionalInterface
interface ItemPrecondition {

  boolean holdsFor(ReadItem currentItem);
}

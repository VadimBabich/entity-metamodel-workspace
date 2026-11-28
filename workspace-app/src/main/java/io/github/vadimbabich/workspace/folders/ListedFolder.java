package io.github.vadimbabich.workspace.folders;

// For the top level, the folder is the company's root.
record ListedFolder(long companyId, long folderId, ListingScope scope) {
}

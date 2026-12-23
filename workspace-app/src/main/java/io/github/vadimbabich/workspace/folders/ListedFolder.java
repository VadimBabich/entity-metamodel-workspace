package io.github.vadimbabich.workspace.folders;

import io.github.vadimbabich.workspace.query.ListingFilters;

// For the top level, the shared items and the trash, the folder is the company's root.
record ListedFolder(long companyId, long folderId, ListingScope scope, ListingFilters filters) {
}

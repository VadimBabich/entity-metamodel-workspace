package io.github.vadimbabich.workspace.web;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The key signs the cursor of every list, not only of folder listings. */
@ConfigurationProperties("workspace.listing")
public record ListingProperties(@Nullable String cursorKey) {
}

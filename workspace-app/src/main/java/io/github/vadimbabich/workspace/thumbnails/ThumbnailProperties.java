package io.github.vadimbabich.workspace.thumbnails;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * The source size bounds the heap one drawing takes, as the image is held in memory; the pixel count bounds the work.
 */
@ConfigurationProperties(ThumbnailProperties.PREFIX)
public record ThumbnailProperties(
    @DefaultValue("256") int edge,
    @DefaultValue("50000000") long maxPixels,
    @DefaultValue("16000000") long maxProgressivePixels,
    @DefaultValue("25MB") DataSize maxSourceSize,
    @DefaultValue("3") int attempts,
    @DefaultValue("20") int perRun) {

  static final String PREFIX = "workspace.thumbnails";

  public ThumbnailProperties {
    requireAtLeastOne("edge", edge);
    requireAtLeastOne("max-pixels", maxPixels);
    requireAtLeastOne("max-progressive-pixels", maxProgressivePixels);
    requireAtLeastOne("max-source-size", maxSourceSize.toBytes());
    requireAtLeastOne("attempts", attempts);
    requireAtLeastOne("per-run", perRun);

    if (maxSourceSize.toBytes() > Integer.MAX_VALUE) {
      throw new IllegalStateException(
          PREFIX + ".max-source-size must fit one array of bytes, but is " + maxSourceSize);
    }
  }

  private static void requireAtLeastOne(String setting, long limit) {
    if (limit < 1) {
      throw new IllegalStateException(PREFIX + "." + setting + " must be at least 1, but is " + limit);
    }
  }
}

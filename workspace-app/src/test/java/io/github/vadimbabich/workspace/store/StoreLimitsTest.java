package io.github.vadimbabich.workspace.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.util.unit.DataSize;

@DisplayName("The configured limits of uploads and of the store refuse values that would disable them")
class StoreLimitsTest {

  private static final Duration SOME_TIME = Duration.ofSeconds(1);

  @Test
  @DisplayName("an upload holds at least one byte, 100 MB by default, and its sender gets some time")
  void anUploadHoldsAtLeastOneByteAndItsSenderGetsSomeTime() {
    UploadProperties unconfigured = new Binder(new MapConfigurationPropertySource())
        .bindOrCreate("workspace.uploads", UploadProperties.class);

    assertThat(unconfigured.maxSize()).isEqualTo(DataSize.ofMegabytes(100));
    assertThat(new UploadProperties(DataSize.ofBytes(1), SOME_TIME, SOME_TIME).maxSize()).isEqualTo(DataSize.ofBytes(1));

    assertThatThrownBy(() -> new UploadProperties(DataSize.ofBytes(0), SOME_TIME, SOME_TIME))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.uploads.max-size");
    assertThatThrownBy(() -> new UploadProperties(DataSize.ofBytes(1), Duration.ZERO, SOME_TIME))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.uploads.idle-timeout");
    assertThatThrownBy(() -> new UploadProperties(DataSize.ofBytes(1), SOME_TIME, Duration.ZERO))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.uploads.time-limit");
  }

  @Test
  @DisplayName("each direction gets at least one transfer, and both together leave a connection free")
  void eachDirectionGetsATransferAndBothLeaveAConnectionFree() {
    assertThat(storeWith(3, 1, 1).downloadsAtOnce()).isEqualTo(1);

    assertThatThrownBy(() -> storeWith(2, 1, 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.store.connections");
    assertThatThrownBy(() -> storeWith(3, 0, 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.store.uploads-at-once");
    assertThatThrownBy(() -> storeWith(3, 1, 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("workspace.store.downloads-at-once");
  }

  @Test
  void theSecretKeyIsNotPrinted() {
    assertThat(storeWith(3, 1, 1)).asString().contains("the-bucket").doesNotContain("the-secret");
  }

  private static StoreProperties storeWith(int connections, int uploadsAtOnce, int downloadsAtOnce) {
    return new StoreProperties(
        URI.create("http://localhost:7070"), "us-east-1", "the-bucket", "the-key", "the-secret", true,
        SOME_TIME, SOME_TIME, SOME_TIME, connections, uploadsAtOnce, downloadsAtOnce, SOME_TIME, 1000);
  }
}

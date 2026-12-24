package io.github.vadimbabich.workspace.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/** The content store of the local stack. A directory made before the gateway starts is a bucket. */
@TestConfiguration(proxyBeanMethods = false)
@Import(StoredObjects.class)
public class TestStore {

  private static final int STORE_PORT = 7070;
  private static final String ACCESS_KEY = "integration-tests";
  private static final String SECRET_KEY = "integration-tests-secret-key";
  private static final String BUCKET = "workspace-content";

  @Bean
  GenericContainer<?> contentStoreContainer() {
    DockerImageName storeImage = DockerImageName.parse(ComposeImages.imageOf("s3"));
    String gatewayOverAnEmptyBucket = "mkdir -p /data/%s && exec versitygw posix /data".formatted(BUCKET);

    return new GenericContainer<>(storeImage)
        .withCreateContainerCmdModifier(container -> container.withEntrypoint("sh", "-c", gatewayOverAnEmptyBucket))
        .withEnv("ROOT_ACCESS_KEY", ACCESS_KEY)
        .withEnv("ROOT_SECRET_KEY", SECRET_KEY)
        .withExposedPorts(STORE_PORT)
        .waitingFor(Wait.forListeningPort());
  }

  @Bean
  DynamicPropertyRegistrar contentStoreAddress(GenericContainer<?> contentStoreContainer) {
    return registry -> {
      registry.add("workspace.store.endpoint", () -> endpointOf(contentStoreContainer));
      registry.add("workspace.store.bucket", () -> BUCKET);
      registry.add("workspace.store.access-key", () -> ACCESS_KEY);
      registry.add("workspace.store.secret-key", () -> SECRET_KEY);
    };
  }

  private static String endpointOf(GenericContainer<?> storeContainer) {
    return "http://" + storeContainer.getHost() + ":" + storeContainer.getMappedPort(STORE_PORT);
  }
}

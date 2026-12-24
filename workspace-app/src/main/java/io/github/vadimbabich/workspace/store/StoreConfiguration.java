package io.github.vadimbabich.workspace.store;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3AsyncClientBuilder;

@Configuration(proxyBeanMethods = false)
class StoreConfiguration {

  private static final long SMALLEST_PART_S3_ACCEPTS = 5 * 1024 * 1024L;

  // Three, not two: the client sends the first part once the second is complete, and stops reading when one more chunk
  // would not fit. With room for two parts alone it would wait for ever.
  private static final long PARTS_HELD_PER_UPLOAD = 3;

  @Bean(destroyMethod = "close")
  S3AsyncClient contentStoreClient(StoreProperties properties) {
    return builderFor(properties).build();
  }

  // The multipart client accepts a body of unknown length but buffers each upload in memory, so the buffer is smaller
  // than the SDK's own. The default checksum settings let the store refuse damaged bytes.
  static S3AsyncClientBuilder builderFor(StoreProperties properties) {
    AwsBasicCredentials credentials = AwsBasicCredentials.create(properties.accessKey(), properties.secretKey());
    NettyNioAsyncHttpClient.Builder connections = NettyNioAsyncHttpClient.builder()
        .maxConcurrency(properties.connections())
        .connectionTimeout(properties.connectTimeout())
        .connectionAcquisitionTimeout(properties.callTimeout())
        .readTimeout(properties.idleTimeout())
        .writeTimeout(properties.idleTimeout());

    return S3AsyncClient.builder()
        .endpointOverride(properties.endpoint())
        .region(Region.of(properties.region()))
        .forcePathStyle(properties.pathStyle())
        .credentialsProvider(StaticCredentialsProvider.create(credentials))
        .httpClientBuilder(connections)
        .multipartEnabled(true)
        .multipartConfiguration(parts -> parts
            .minimumPartSizeInBytes(SMALLEST_PART_S3_ACCEPTS)
            .thresholdInBytes(SMALLEST_PART_S3_ACCEPTS)
            .apiCallBufferSizeInBytes(PARTS_HELD_PER_UPLOAD * SMALLEST_PART_S3_ACCEPTS));
  }
}

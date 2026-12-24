package io.github.vadimbabich.workspace.support;

import java.util.HashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.S3Object;

/** What the store holds, read past the application. */
public class StoredObjects {

  private final S3AsyncClient client;
  private final String bucket;

  StoredObjects(S3AsyncClient client, @Value("${workspace.store.bucket}") String bucket) {
    this.client = client;
    this.bucket = bucket;
  }

  public Set<String> keys() {
    Set<String> keys = new HashSet<>();

    client.listObjectsV2Paginator(listing -> listing.bucket(bucket))
        .contents()
        .subscribe((S3Object object) -> keys.add(object.key()))
        .join();

    return keys;
  }

  public byte[] bytesAt(String storageKey) {
    return client.getObject(object -> object.bucket(bucket).key(storageKey), AsyncResponseTransformer.toBytes())
        .join()
        .asByteArray();
  }

  public void remove(String storageKey) {
    client.deleteObject(object -> object.bucket(bucket).key(storageKey)).join();
  }
}

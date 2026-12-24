package io.github.vadimbabich.workspace.support;

import java.util.HashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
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

  public void put(String storageKey, byte[] bytes) {
    client.putObject(object -> object.bucket(bucket).key(storageKey), AsyncRequestBody.fromBytes(bytes)).join();
  }

  /** Leaves the upload unfinished, as a crash would. */
  public void beginUpload(String storageKey) {
    client.createMultipartUpload(upload -> upload.bucket(bucket).key(storageKey)).join();
  }

  public void abortUploads() {
    client.listMultipartUploadsPaginator(listing -> listing.bucket(bucket))
        .uploads()
        .subscribe(this::abort)
        .join();
  }

  private void abort(MultipartUpload upload) {
    client.abortMultipartUpload(abortion -> abortion.bucket(bucket).key(upload.key()).uploadId(upload.uploadId()))
        .join();
  }

  public Set<String> keysOfUnfinishedUploads() {
    Set<String> keys = new HashSet<>();

    client.listMultipartUploadsPaginator(listing -> listing.bucket(bucket))
        .uploads()
        .subscribe((MultipartUpload upload) -> keys.add(upload.key()))
        .join();

    return keys;
  }

  public void remove(String storageKey) {
    client.deleteObject(object -> object.bucket(bucket).key(storageKey)).join();
  }
}

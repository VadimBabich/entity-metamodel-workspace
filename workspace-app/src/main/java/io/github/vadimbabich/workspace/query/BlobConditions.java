package io.github.vadimbabich.workspace.query;

import io.github.vadimbabich.entitymetamodel.runtime.Condition;
import io.github.vadimbabich.entitymetamodel.runtime.EntityRef;
import io.github.vadimbabich.entitymetamodel.runtime.PropertyRef;
import io.github.vadimbabich.workspace.domain.Blob;
import io.github.vadimbabich.workspace.domain.Blob__;

/** Join conditions between a row and the blob that holds its bytes. */
public final class BlobConditions {

  private BlobConditions() {
  }

  /** Names the company as well, so that no row is joined to the bytes of another company. */
  public static <T> Condition isTheBlob(EntityRef<Blob> blob, PropertyRef<T, Long> blobId,
      PropertyRef<T, Long> companyId) {
    Condition sameBlob = Blob__.ID.of(blob).eq(blobId);
    Condition sameCompany = Blob__.COMPANY_ID.of(blob).eq(companyId);

    return sameBlob.and(sameCompany);
  }
}

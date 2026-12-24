-- Runs as its owner, deliberately: under row security the sweep would take the bytes of every other company for
-- unnamed, and delete them.
create view referenced_storage_key as
  select blob.blob_id,
         blob.storage_key,
         blob.stored_etag
  from blob;

grant select on referenced_storage_key to ${appRole};

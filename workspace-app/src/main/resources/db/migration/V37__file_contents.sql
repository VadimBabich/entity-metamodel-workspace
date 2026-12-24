-- Null for blobs recorded before the application stored bytes. The store's tag reveals an overwritten object, the
-- digest a damaged one.
alter table blob add column sha256 text;
alter table blob add column stored_etag text;
alter table blob add constraint blob_sha256_check check (sha256 ~ '^[0-9a-f]{64}$');

-- When a version pointing at the blob was last deleted. It only shortens the search for unused blobs: whether one may
-- go is decided by the foreign key of version.
alter table blob add column released_at timestamptz;

create index blob_released on blob (company_id, blob_id) where released_at is not null;

update blob
set released_at = now()
where not exists (
  select 1 from version
  where version.company_id = blob.company_id
    and version.blob_id = blob.blob_id);

-- The detected type of each version's own bytes: an older version is served as what it is, not as what its file has
-- become.
alter table version add column content_type text;
alter table version add column media_kind smallint;
alter table version add constraint version_media_kind_check check (media_kind between 1 and 6);
alter table version add constraint version_content_type_check
  check (content_type ~ '^[a-z0-9][a-z0-9!#$&^_.+-]{0,126}/[a-z0-9][a-z0-9!#$&^_.+-]{0,126}$');

update version
set content_type = file.content_type,
    media_kind = file.media_kind
from node file
where file.company_id = version.company_id
  and file.node_id = version.node_id;

create or replace function version_describes_its_file() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  perform 1 from node
  where node.company_id = new.company_id
    and node.node_id = new.node_id
  for no key update;

  update node
  set size_bytes = new.size_bytes,
      content_type = coalesce(new.content_type, node.content_type),
      media_kind = coalesce(new.media_kind, node.media_kind),
      modified_by = case when node.modified_at > new.created_at then node.modified_by else new.author end,
      modified_at = greatest(node.modified_at, new.created_at)
  where node.company_id = new.company_id
    and node.node_id = new.node_id
    and not exists (
      select 1 from version newer
      where newer.company_id = new.company_id
        and newer.node_id = new.node_id
        and (newer.created_at, newer.version_id) > (new.created_at, new.version_id));

  return null;
end
$$;

-- An upload that waited for another's has the older transaction time, and would become an old version the moment it is
-- stored. A time given on purpose is kept.
create function version_is_the_newest() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  select greatest(new.created_at, max(earlier.created_at))
  into new.created_at
  from version earlier
  where earlier.company_id = new.company_id
    and earlier.node_id = new.node_id;

  return new;
end
$$;

create trigger version_is_the_newest before insert on version
  for each row when (new.created_at = now()) execute function version_is_the_newest();

-- The rows are locked in one order first, or two purges that share blobs could each wait for the other.
create function version_releases_its_blob() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  perform 1
  from blob
  where (blob.company_id, blob.blob_id) in (select company_id, blob_id from deleted_versions)
  order by blob.blob_id
  for no key update;

  update blob
  set released_at = now()
  where (blob.company_id, blob.blob_id) in (select company_id, blob_id from deleted_versions);

  return null;
end
$$;

create trigger version_releases_its_blob after delete on version
  referencing old table as deleted_versions
  for each statement execute function version_releases_its_blob();

create view unused_blob with (security_invoker = true) as
  select released.blob_id,
         released.company_id,
         released.storage_key
  from blob released
  where released.released_at is not null
    and not exists (
      select 1 from version
      where version.company_id = released.company_id
        and version.blob_id = released.blob_id);

-- Runs as its owner, as company_with_pending_operation does and for the same reason. It gives away company ids only.
create view company_with_unused_blob as
  select distinct released.company_id
  from blob released
  where released.released_at is not null
    and not exists (
      select 1 from version
      where version.company_id = released.company_id
        and version.blob_id = released.blob_id);

grant select on unused_blob to ${appRole};
grant select on company_with_unused_blob to ${appRole};
grant select, delete on blob to ${appRole};
grant insert (company_id, storage_key, sha256, stored_etag) on blob to ${appRole};
grant insert (content_type, media_kind) on version to ${appRole};

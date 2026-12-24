-- A version never changes, so its rendition is never stale. The purge removes the row; its blob then counts as unused
-- and is deleted with the others.
create table rendition (
  rendition_id bigint      generated always as identity (maxvalue 9007199254740991),
  company_id   bigint      not null,
  version_id   bigint      not null,
  kind         text        not null,
  status       text        not null default 'pending',
  -- failures for a reason that may pass
  attempts     smallint    not null default 0,
  blob_id      bigint,
  width        integer,
  height       integer,
  created_at   timestamptz not null default now(),
  queued_at    timestamptz not null default now(),
  constraint rendition_pkey primary key (rendition_id),
  constraint rendition_company_id_version_id_kind_key unique (company_id, version_id, kind),
  constraint rendition_company_id_version_id_fkey foreign key (company_id, version_id)
    references version (company_id, version_id) on delete restrict,
  constraint rendition_company_id_blob_id_fkey foreign key (company_id, blob_id)
    references blob (company_id, blob_id) on delete restrict,
  constraint rendition_kind_check check (kind in ('thumbnail')),
  constraint rendition_status_check check (status in ('pending', 'ready', 'failed')),
  constraint rendition_attempts_check check (attempts >= 0),
  constraint rendition_ready_check check (
    case when status = 'ready'
      then blob_id is not null and width > 0 and height > 0
      else blob_id is null and width is null and height is null
    end)
);

create index rendition_pending on rendition (company_id, queued_at, rendition_id) where status = 'pending';
create index rendition_company_id_blob_id on rendition (company_id, blob_id);

alter table rendition enable row level security;

create policy rendition_company on rendition
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

-- By trigger, so that an upload, a new version and a copy cannot differ. The JDK decodes these types.
create function version_asks_for_its_thumbnail() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  insert into rendition (company_id, version_id, kind)
  values (new.company_id, new.version_id, 'thumbnail');

  return null;
end
$$;

create trigger version_asks_for_its_thumbnail after insert on version
  for each row when (new.content_type in ('image/png', 'image/jpeg', 'image/gif'))
  execute function version_asks_for_its_thumbnail();

insert into rendition (company_id, version_id, kind)
select version.company_id, version.version_id, 'thumbnail'
from version
where version.content_type in ('image/png', 'image/jpeg', 'image/gif');

create function rendition_releases_its_blob() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  update blob
  set released_at = now()
  where (blob.company_id, blob.blob_id) in (
    select company_id, blob_id from deleted_renditions where blob_id is not null);

  return null;
end
$$;

create trigger rendition_releases_its_blob after delete on rendition
  referencing old table as deleted_renditions
  for each statement execute function rendition_releases_its_blob();

-- Adds the renditions, which go before the versions their foreign key names.
create or replace function purge_item_with_all_below() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp
  set plan_cache_mode = force_custom_plan as $$
declare
  locked_ids bigint[];
  removed_ids bigint[];
begin
  perform 1
  from node item
  where item.company_id = old.company_id
    and item.node_id = old.node_id
    and item.deleted_at = old.trashed_at
  for update;

  if not found then
    return null;
  end if;

  select array_agg(found_id) into locked_ids
  from node_ids_within(old.company_id, old.node_id) as found_id;

  perform 1
  from node item
  where item.company_id = old.company_id and item.node_id = any (locked_ids)
  order by item.node_id
  for update;

  select array_agg(still_within.node_id) into removed_ids
  from (
    select unnest(locked_ids) as node_id
    intersect
    select node_ids_within(old.company_id, old.node_id)
  ) still_within;

  delete from rendition
  using version
  where version.company_id = old.company_id
    and version.node_id = any (removed_ids)
    and rendition.company_id = version.company_id
    and rendition.version_id = version.version_id;

  delete from version where company_id = old.company_id and node_id = any (removed_ids);
  delete from acl.access_policy where company_id = old.company_id and node_id = any (removed_ids);
  delete from node where company_id = old.company_id and node_id = any (removed_ids);

  return old;
end
$$;

create or replace view unused_blob with (security_invoker = true) as
  select released.blob_id,
         released.company_id,
         released.storage_key
  from blob released
  where released.released_at is not null
    and not exists (
      select 1 from version
      where version.company_id = released.company_id
        and version.blob_id = released.blob_id)
    and not exists (
      select 1 from rendition
      where rendition.company_id = released.company_id
        and rendition.blob_id = released.blob_id);

create or replace view company_with_unused_blob as
  select distinct released.company_id
  from blob released
  where released.released_at is not null
    and not exists (
      select 1 from version
      where version.company_id = released.company_id
        and version.blob_id = released.blob_id)
    and not exists (
      select 1 from rendition
      where rendition.company_id = released.company_id
        and rendition.blob_id = released.blob_id);

-- Newest in the order version_describes_its_file uses.
create view current_rendition with (security_invoker = true) as
  select rendition.rendition_id,
         rendition.company_id,
         version.node_id,
         rendition.version_id,
         rendition.kind,
         rendition.status,
         rendition.blob_id,
         rendition.width,
         rendition.height
  from rendition
  join version
    on version.company_id = rendition.company_id
   and version.version_id = rendition.version_id
  where not exists (
    select 1 from version newer
    where newer.company_id = version.company_id
      and newer.node_id = version.node_id
      and (newer.created_at, newer.version_id) > (version.created_at, version.version_id));

-- Runs as its owner for the reason company_with_unused_blob does; it gives away company ids only.
create view company_with_pending_rendition as
  select distinct pending.company_id
  from rendition pending
  where pending.status = 'pending';

grant select on rendition to ${appRole};
grant update (status, attempts, blob_id, width, height, queued_at) on rendition to ${appRole};
grant select on current_rendition to ${appRole};
grant select on company_with_pending_rendition to ${appRole};

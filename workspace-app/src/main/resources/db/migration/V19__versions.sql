-- The key a version's foreign key names, so that a version can only belong to a file.
alter table node add constraint node_company_id_node_id_kind_rank_key unique (company_id, node_id, kind_rank);

create table blob (
  blob_id     bigint      generated always as identity (maxvalue 9007199254740991),
  company_id  bigint      not null,
  storage_key text        not null,
  created_at  timestamptz not null default now(),
  constraint blob_pkey primary key (blob_id),
  constraint blob_storage_key_key unique (storage_key),
  constraint blob_company_id_blob_id_key unique (company_id, blob_id),
  constraint blob_company_id_fkey foreign key (company_id) references company (company_id) on delete restrict
);

create table version (
  version_id bigint      generated always as identity (maxvalue 9007199254740991),
  company_id bigint      not null,
  node_id    bigint      not null,
  kind_rank  smallint    not null default 1,
  blob_id    bigint      not null,
  size_bytes bigint      not null,
  author     text        not null,
  created_at timestamptz not null default now(),
  constraint version_pkey primary key (version_id),
  constraint version_company_id_version_id_key unique (company_id, version_id),
  constraint version_company_id_node_id_kind_rank_fkey foreign key (company_id, node_id, kind_rank)
    references node (company_id, node_id, kind_rank) on delete restrict,
  constraint version_company_id_blob_id_fkey foreign key (company_id, blob_id)
    references blob (company_id, blob_id) on delete restrict,
  constraint version_kind_rank_check check (kind_rank = 1),
  constraint version_size_bytes_check check (size_bytes >= 0)
);

create index version_page on version (company_id, node_id, created_at desc, version_id desc);
create index version_company_id_blob_id on version (company_id, blob_id);

alter table blob enable row level security;

create policy blob_company on blob
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

alter table version enable row level security;

create policy version_company on version
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

grant select on version to ${appRole};

-- The file row carries what its newest version says, the greatest (created_at, version_id), so that a listing sorts
-- and filters on its own columns. A version written with an older time than the newest leaves the file as it is, and
-- one older than the file's last change gives it its size but never moves that change back.
-- The lock before the update is not redundant: after waiting for it, the check takes a fresh view and sees a newer
-- version committed meanwhile, which a stable function or a bare update would miss.
create function version_describes_its_file() returns trigger
language plpgsql set search_path = pg_catalog, public, pg_temp as $$
begin
  perform 1 from node
  where node.company_id = new.company_id
    and node.node_id = new.node_id
  for no key update;

  update node
  set size_bytes = new.size_bytes,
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

create trigger version_describes_its_file after insert on version
  for each row execute function version_describes_its_file();

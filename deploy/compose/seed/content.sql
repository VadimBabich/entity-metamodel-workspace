create function pg_temp.seeded_folder(company bigint, parent bigint, folder_name text, owner_sub text)
returns bigint language plpgsql as $$
declare
  folder_id bigint;
begin
  insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
  values (company, parent, 0, folder_name, owner_sub, owner_sub)
  returning node_id into folder_id;

  insert into node (company_id, parent_id, kind_rank, name, size_bytes, media_kind, content_type, created_by, owner)
  values
    (company, folder_id, 0, 'drafts', 0, 0, null, owner_sub, owner_sub),
    (company, folder_id, 1, 'brief.txt', 2048, 5, 'text/plain', owner_sub, owner_sub),
    (company, folder_id, 1, 'budget.txt', 4096, 5, 'text/plain', owner_sub, owner_sub);

  -- One version per file. These keys name no object in the store, so a download answers that the content is missing.
  with seeded_file as (
    select node_id, size_bytes, 'demonstration/' || node_id || '/1' as storage_key
    from node
    where parent_id = folder_id and kind_rank = 1
  ), stored as (
    insert into blob (company_id, storage_key)
    select company, storage_key from seeded_file
    returning blob_id, storage_key
  )
  insert into version (company_id, node_id, blob_id, size_bytes, author)
  select company, seeded_file.node_id, stored.blob_id, seeded_file.size_bytes, owner_sub
  from seeded_file
  join stored using (storage_key);

  return folder_id;
end
$$;

do $$
declare
  alice constant text := '00000000-0000-4000-8000-00000000a11c';
  carol constant text := '00000000-0000-4000-8000-0000000c0001';
  frank constant text := '00000000-0000-4000-8000-0000000f0001';
  bob constant text := '00000000-0000-4000-8000-000000000b0b';
  acme bigint;
  globex bigint;
  acme_root bigint;
  globex_root bigint;
  handbook bigint;
  unshared bigint;
begin
  select company_id into acme from company where alias = 'acme';
  select company_id into globex from company where alias = 'globex';
  select node_id into acme_root from node where company_id = acme and parent_id is null;
  select node_id into globex_root from node where company_id = globex and parent_id is null;

  if exists (select 1 from node where parent_id = acme_root and name = 'projects') then
    raise notice 'the demonstration folders are already seeded';
    return;
  end if;

  -- A database seeded before the access model keeps its old folders, which the migration moved under the root.
  if exists (select 1 from node where parent_id in (acme_root, globex_root)) then
    raise exception 'the companies already hold folders from an earlier seed; remove the database volume '
      '(docker volume rm workspace_postgres-data) and start again';
  end if;

  perform pg_temp.seeded_folder(acme, acme_root, 'projects', alice);
  handbook := pg_temp.seeded_folder(acme, acme_root, 'handbook', frank);
  unshared := pg_temp.seeded_folder(acme, acme_root, 'unshared', carol);
  perform pg_temp.seeded_folder(globex, globex_root, 'globex-projects', bob);

  -- frank's handbook is list-only for everyone else, and its brief readable by all.
  insert into acl.access_policy (company_id, node_id, attributes, level, set_by) values
    (acme, handbook, '{}', 1, frank),
    (acme, (select node_id from node where parent_id = handbook and name = 'brief.txt'), '{}', 2, frank),
    (acme, unshared, '{}', 0, carol);
end
$$;

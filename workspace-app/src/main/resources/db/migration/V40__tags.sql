-- The key folds the name as an item's name is folded, so that Invoice and invoice are one tag.
create table tag (
  tag_id     bigint      generated always as identity (maxvalue 9007199254740991),
  company_id bigint      not null,
  name       text        not null,
  name_key   text        generated always as (node_name_key(name)) stored,
  created_by text        not null,
  created_at timestamptz not null default now(),
  constraint tag_pkey primary key (tag_id),
  constraint tag_company_id_tag_id_key unique (company_id, tag_id),
  constraint tag_company_id_name_key_key unique (company_id, name_key),
  constraint tag_company_id_fkey foreign key (company_id) references company (company_id) on delete restrict,
  constraint tag_name_assigned_check check (unicode_assigned(name))
);

create table item_tag (
  item_tag_id bigint      generated always as identity (maxvalue 9007199254740991),
  company_id  bigint      not null,
  node_id     bigint      not null,
  tag_id      bigint      not null,
  attached_by text        not null,
  attached_at timestamptz not null default now(),
  constraint item_tag_pkey primary key (item_tag_id),
  constraint item_tag_company_id_node_id_tag_id_key unique (company_id, node_id, tag_id),
  constraint item_tag_company_id_node_id_fkey foreign key (company_id, node_id)
    references node (company_id, node_id) on delete restrict,
  constraint item_tag_company_id_tag_id_fkey foreign key (company_id, tag_id)
    references tag (company_id, tag_id) on delete restrict
);

create index item_tag_company_id_tag_id on item_tag (company_id, tag_id, node_id);

alter table tag enable row level security;

create policy tag_company on tag
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

alter table item_tag enable row level security;

create policy item_tag_company on item_tag
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

-- Taken after every row lock, by whoever links a tag or removes an unused one: otherwise a tag found could be gone
-- before its link is written. Two numbers keep it apart from the company's one-number lock; family 1 is the jobs'.
-- The short wait ends as 55P03, so that a queued change does not keep its connection from other requests.
create function company_tags_lock(p_company_id bigint) returns void
language sql set search_path = pg_catalog, pg_temp set lock_timeout = '2s' as $$
  select pg_advisory_xact_lock(2, p_company_id::integer)
$$;

-- Locks the tags in a statement of its own: only a later statement sees a link that another transaction was writing.
-- Runs with its caller's rights, as the application may not delete a tag.
create function unused_tags_are_gone(p_company_id bigint, p_tag_ids bigint[]) returns void
language plpgsql set search_path = pg_catalog, public, pg_temp as $$
begin
  perform company_tags_lock(p_company_id);

  perform 1
  from tag
  where tag.company_id = p_company_id and tag.tag_id = any (p_tag_ids)
  order by tag.tag_id
  for update;

  delete from tag
  where tag.company_id = p_company_id
    and tag.tag_id = any (p_tag_ids)
    and not exists (
      select 1 from item_tag link
      where link.company_id = tag.company_id and link.tag_id = tag.tag_id);
end
$$;

create function tag_without_items_is_gone() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
declare
  left_tags record;
begin
  for left_tags in
    select company_id, array_agg(distinct tag_id) as tag_ids
    from removed_links
    group by company_id
    order by company_id
  loop
    perform unused_tags_are_gone(left_tags.company_id, left_tags.tag_ids);
  end loop;

  return null;
end
$$;

-- Triggers fire in the order of their names, and audit_tag_removed must read the tag's name first. Not inside another
-- trigger: the purge removes unused tags itself, last.
create trigger item_tag_leaves_no_unused_tag after delete on item_tag
  referencing old table as removed_links
  for each statement
  when (pg_trigger_depth() = 0)
  execute function tag_without_items_is_gone();

alter table audit.record drop constraint record_subject_check;
alter table audit.record add constraint record_subject_check check (subject in ('item', 'policy', 'tag'));

create function audit.record_tag_changes() returns trigger
language plpgsql security definer
set search_path = pg_catalog, public, pg_temp
set enable_nestloop = off as $$
begin
  if tg_op = 'INSERT' then
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select created.company_id, audit.actor(), audit.request_id(), 'tag', 'create', created.node_id,
           jsonb_build_object('name', jsonb_build_object('new', tag.name))
    from created_rows created
    join tag on tag.company_id = created.company_id and tag.tag_id = created.tag_id;
  else
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select deleted.company_id, audit.actor(), audit.request_id(), 'tag', 'delete', deleted.node_id,
           jsonb_build_object('name', jsonb_build_object('old', tag.name))
    from deleted_rows deleted
    join tag on tag.company_id = deleted.company_id and tag.tag_id = deleted.tag_id;
  end if;

  return null;
end
$$;

create trigger audit_tag_set after insert on item_tag
  referencing new table as created_rows
  for each statement execute function audit.record_tag_changes();

create trigger audit_tag_removed after delete on item_tag
  referencing old table as deleted_rows
  for each statement execute function audit.record_tag_changes();

create trigger audit_tag_truncated after truncate on item_tag
  for each statement execute function audit.record_truncation('tag');

-- Adds the links, which go before the items. Unused tags go last, so that the company's tags are not locked through
-- the removal of the items, which takes seconds for a large folder.
create or replace function purge_item_with_all_below() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp
  set plan_cache_mode = force_custom_plan as $$
declare
  locked_ids bigint[];
  removed_ids bigint[];
  left_tag_ids bigint[];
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

  with removed_links as (
    delete from item_tag
    where company_id = old.company_id and node_id = any (removed_ids)
    returning tag_id
  )
  select array_agg(distinct tag_id) into left_tag_ids from removed_links;

  delete from acl.access_policy where company_id = old.company_id and node_id = any (removed_ids);
  delete from node where company_id = old.company_id and node_id = any (removed_ids);

  if left_tag_ids is not null then
    perform unused_tags_are_gone(old.company_id, left_tag_ids);
  end if;

  return old;
end
$$;

-- By column: the ids, the key and the times are the database's. The application never changes or deletes a tag.
grant select on tag, item_tag to ${appRole};
grant insert (company_id, name, created_by) on tag to ${appRole};
grant insert (company_id, node_id, tag_id, attached_by) on item_tag to ${appRole};
grant delete on item_tag to ${appRole};

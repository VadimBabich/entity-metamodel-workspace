-- Work a request was answered 202 for and that is finished later. No foreign key to the item: an operation outlives
-- the item it removed.
create table operation (
  operation_id    bigint      generated always as identity (maxvalue 9007199254740991),
  company_id      bigint      not null,
  kind            text        not null,
  state           text        not null,
  item_id         bigint      not null,
  item_trashed_at timestamptz not null,
  created_by      text        not null,
  created_at      timestamptz not null default now(),
  finished_at     timestamptz,
  -- the code of the refusal the same request would get now; null when the failure was not the request's
  problem_code    text,
  constraint operation_pkey primary key (operation_id),
  constraint operation_company_id_fkey foreign key (company_id) references company (company_id) on delete restrict,
  constraint operation_kind_check check (kind in ('purge')),
  constraint operation_state_check check (state in ('pending', 'succeeded', 'failed')),
  constraint operation_finished_at_check check ((state = 'pending') = (finished_at is null)),
  constraint operation_problem_code_check check (problem_code is null or state = 'failed')
);

create index operation_pending on operation (company_id, operation_id) where state = 'pending';

alter table operation enable row level security;

create policy operation_company on operation
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

grant select, delete on operation to ${appRole};
grant insert (company_id, kind, state, item_id, item_trashed_at, created_by) on operation to ${appRole};
grant update (state, finished_at, problem_code) on operation to ${appRole};

-- The items that are in the trash by their own mark, and whether anything lies below each. Deleting a row here is
-- the only way the application removes an item: it holds no delete on node, version or acl.access_policy, so it can
-- remove nothing that is not in the trash.
create view purgeable_item with (security_invoker = true) as
  select item.node_id,
         item.company_id,
         item.deleted_at as trashed_at,
         exists (select 1 from node child
                 where child.company_id = item.company_id
                   and child.parent_id = item.node_id) as holds_items
  from node item
  where item.deleted_at is not null;

-- Removes the item with everything below it, also what was trashed there on its own, with the versions and the
-- policies of each. The blobs stay: no bytes are stored yet, and a blob may serve another version.
-- The row is locked and its mark compared first: an item restored, or restored and trashed again, since the
-- statement read it is left alone, and the statement then reports no row.
-- An item created below meanwhile fails the removal through node's foreign key on its parent.
create function purge_item_with_all_below() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
declare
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

  with recursive removed as (
    select item.node_id, 0 as depth
    from node item
    where item.company_id = old.company_id and item.node_id = old.node_id
    union all
    select child.node_id, above.depth + 1
    from node child
    join removed above on child.parent_id = above.node_id
    -- Bounded like the other walks: a folder that is its own ancestor would never be left.
    where child.company_id = old.company_id and above.depth < 1000
  )
  select array_agg(removed.node_id) into removed_ids from removed;

  delete from version where company_id = old.company_id and node_id = any (removed_ids);
  delete from acl.access_policy where company_id = old.company_id and node_id = any (removed_ids);
  delete from node where company_id = old.company_id and node_id = any (removed_ids);

  return old;
end
$$;

create trigger purge_item_with_all_below instead of delete on purgeable_item
  for each row execute function purge_item_with_all_below();

grant select, delete on purgeable_item to ${appRole};

-- The two views below run as their owner, deliberately: row security shows the application no company's rows until
-- a transaction names the company, and the purge jobs must first learn which companies have work. They give away
-- company ids and one time, nothing of an item.
create view company_with_pending_operation as
  select distinct pending.company_id
  from operation pending
  where pending.state = 'pending';

grant select on company_with_pending_operation to ${appRole};

create view company_trash_age as
  select trashed.company_id,
         min(trashed.deleted_at) as oldest_trashed_at
  from node trashed
  where trashed.deleted_at is not null
  group by trashed.company_id;

grant select on company_trash_age to ${appRole};

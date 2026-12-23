create function node_ids_within(p_company bigint, p_folder bigint) returns setof bigint
language sql stable set search_path = pg_catalog, public, pg_temp
  set plan_cache_mode = force_custom_plan as $$
  with recursive within as (
    select item.node_id, 0 as depth
    from node item
    where item.company_id = p_company and item.node_id = p_folder
    union all
    select child.node_id, above.depth + 1
    from node child
    join within above on child.parent_id = above.node_id
    where child.company_id = p_company and above.depth < 1000
  )
  select within.node_id from within
$$;

create or replace function purge_item_with_all_below() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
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

  delete from version where company_id = old.company_id and node_id = any (removed_ids);
  delete from acl.access_policy where company_id = old.company_id and node_id = any (removed_ids);
  delete from node where company_id = old.company_id and node_id = any (removed_ids);

  return old;
end
$$;

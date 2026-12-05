create type acl.listable_folder as (
  node_id bigint,
  passes_down smallint,
  sets_policies boolean,
  owner_on_path boolean
);

-- The folders browsing reaches from a folder, itself included when listable, each with what it passes down; nothing
-- below an unlistable folder is reached. p_depth and p_limit are unbounded when null.
-- It walks level by level and stops at the limit, so it returns whole levels and at most one cut level, the deepest.
-- A recursive query cannot promise that: its level-by-level output is an implementation detail.
create function acl.listable_folders(p_folder bigint, p_depth integer, p_limit integer)
returns setof acl.listable_folder
language plpgsql stable set search_path = pg_catalog, public as $$
declare
  current_level acl.listable_folder[];
  rows_left integer := p_limit;
  depth_reached integer := 0;
begin
  current_level := array(
    select row(start.node_id, passed.passes_down, passed.sets_policies, passed.owner_on_path)::acl.listable_folder
    from node start
    join acl.node_permission allowed
      on allowed.node_id = start.node_id
     and allowed.parent_id = start.parent_id
     and allowed.company_id = start.company_id
    join acl.caller caller on caller.company_id = start.company_id
    cross join lateral acl.folder_access(start.company_id, start.node_id, caller.sub, caller.attributes) passed
    where start.node_id = p_folder
      and start.deleted_at is null
      and allowed.can_list
    limit rows_left);

  while cardinality(current_level) > 0 loop
    return query select * from unnest(current_level);

    rows_left := rows_left - cardinality(current_level);
    exit when depth_reached = p_depth or rows_left <= 0;
    depth_reached := depth_reached + 1;

    -- Folders this deep mean one is its own ancestor, and the walk would not end.
    if depth_reached > 1000 then
      raise exception 'the folders below % are more than 1000 levels deep; one of them is its own ancestor', p_folder
        using errcode = 'data_corrupted';
    end if;

    current_level := array(
      select row(child.node_id, passed.passes_down, passed.sets_policies, passed.owner_on_path)::acl.listable_folder
      from unnest(current_level) above
      join node child on child.parent_id = above.node_id
      join acl.caller caller on caller.company_id = child.company_id
      left join lateral acl.scope_level(child.node_id, caller.attributes) own on true
      cross join lateral acl.folder_access(child.company_id, child.node_id, caller.sub, caller.attributes) passed
      where child.kind_rank = 0
        and child.deleted_at is null
        and acl.granted_level(own.level, above.passes_down, above.owner_on_path,
                              coalesce(child.owner = caller.sub, false), caller.role_level) >= 1
      limit rows_left);
  end loop;
end
$$;

-- What the caller may do with each item browsing reaches below a folder: the children of every folder
-- acl.listable_folders finds. Each such folder's path is read once and its access passed to its children, where
-- acl.node_permission would read the path again for every item of the subtree.
create function acl.subtree_permission_of(p_folder bigint)
returns table (node_id bigint, company_id bigint, parent_id bigint, visible boolean, can_list boolean,
               can_read boolean, can_write boolean, can_delete boolean, can_assign boolean)
language sql stable set search_path = pg_catalog, public as $$
  select item.node_id,
         item.company_id,
         item.parent_id,
         granted.data_level >= 1,
         item.kind_rank = 0 and granted.data_level >= 1,
         granted.data_level >= 2,
         granted.data_level >= 3,
         granted.data_level >= 4,
         caller.role_level = 5 and granted.sets_policies
  from acl.listable_folders(p_folder, null, null) above
  join node item on item.parent_id = above.node_id
  join acl.caller caller on caller.company_id = item.company_id
  left join lateral acl.scope_level(item.node_id, caller.attributes) own on true
  cross join lateral (
    select coalesce(item.owner = caller.sub, false) as yes
  ) owns
  cross join lateral (
    select acl.granted_level(own.level, above.passes_down, above.owner_on_path, owns.yes, caller.role_level)
             as data_level,
           acl.child_sets_policies(own.level, above.sets_policies, above.owner_on_path, owns.yes) as sets_policies
  ) granted
$$;

-- A view cannot take the folder as an argument, so it offers every folder as root_id: a query names one root, and
-- the walk then runs once, for that folder.
create view acl.subtree_permission with (security_invoker = true) as
  select start.node_id as root_id, permitted.*
  from node start
  cross join lateral acl.subtree_permission_of(start.node_id) permitted;

grant select on acl.subtree_permission to ${appRole};

-- How many folders lie between an item and its root, the item counted: the root is at 0, a top-level folder at 1.
-- Bounded like the other walks up, which a folder that is its own ancestor would otherwise never leave.
create function node_depth_of(p_company bigint, p_node bigint) returns integer
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with recursive path as (
    select item.parent_id, 0 as depth
    from node item
    where item.company_id = p_company and item.node_id = p_node
    union all
    select above.parent_id, path.depth + 1
    from node above
    join path on above.node_id = path.parent_id
    where path.depth < 1000
  )
  select max(path.depth) from path
$$;

create view node_depth with (security_invoker = true) as
  select item.node_id,
         item.company_id,
         node_depth_of(item.company_id, item.node_id) as depth
  from node item;

grant select on node_depth to ${appRole};

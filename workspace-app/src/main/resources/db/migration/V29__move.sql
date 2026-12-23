grant update (parent_id) on node to ${appRole};

-- A move is timed as a rename is.
drop trigger node_rename_is_a_modification on node;

alter function node_rename_is_a_modification() rename to node_rename_or_move_is_a_modification;

create trigger node_rename_or_move_is_a_modification before update of name, parent_id on node
  for each row execute function node_rename_or_move_is_a_modification();

-- Whether an item is the given folder or lies below it, at any depth. Bounded like the other walks up, which a
-- folder that is its own ancestor would otherwise never leave.
create function node_lies_within(p_company bigint, p_node bigint, p_folder bigint) returns boolean
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with recursive path as (
    select item.node_id, item.parent_id, 0 as depth
    from node item
    where item.company_id = p_company and item.node_id = p_node
    union all
    select above.node_id, above.parent_id, path.depth + 1
    from node above
    join path on above.node_id = path.parent_id
    where path.depth < 1000
  )
  select exists (select 1 from path where path.node_id = p_folder)
$$;

-- How many levels of folders lie below a folder: 0 when it holds none. Folders in the trash count, because a restore
-- brings them back to where they were.
create function folder_height_of(p_company bigint, p_folder bigint) returns integer
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with recursive below as (
    select folder.node_id, 0 as height
    from node folder
    where folder.company_id = p_company and folder.node_id = p_folder and folder.kind_rank = 0
    union all
    select child.node_id, below.height + 1
    from node child
    join below on child.parent_id = below.node_id
    where child.company_id = p_company and child.kind_rank = 0 and below.height < 1000
  )
  select max(below.height) from below
$$;

create view folder_height with (security_invoker = true) as
  select folder.node_id,
         folder.company_id,
         folder_height_of(folder.company_id, folder.node_id) as height
  from node folder
  where folder.kind_rank = 0;

grant select on folder_height to ${appRole};

create function acl.holds_delete_inside_with_trash(p_company bigint, p_folder bigint) returns boolean
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with folder_inside as materialized (
    select folder.node_id, passed.passes_down, passed.owner_on_path
    from node_ids_within(p_company, p_folder) as inside_id
    join node folder on folder.company_id = p_company and folder.node_id = inside_id
    join acl.caller caller on caller.company_id = p_company
    cross join lateral acl.folder_access(p_company, folder.node_id, caller.sub, caller.attributes) passed
    where folder.kind_rank = 0
  )
  select not exists (
    select 1
    from folder_inside above
    join acl.caller caller on caller.company_id = p_company
    join node item on item.company_id = p_company and item.parent_id = above.node_id
    left join lateral acl.scope_level(item.node_id, caller.attributes) own on true
    where acl.granted_level(own.level, above.passes_down, above.owner_on_path,
                            coalesce(item.owner = caller.sub, false), caller.role_level) < 4)
$$;

create view acl.move_permission with (security_invoker = true) as
  select allowed.node_id,
         allowed.company_id,
         allowed.can_delete
           and acl.holds_delete_inside_with_trash(allowed.company_id, allowed.node_id) as can_move
  from acl.node_permission allowed;

grant select on acl.move_permission to ${appRole};

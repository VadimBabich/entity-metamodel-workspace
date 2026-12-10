-- What the caller may do with each item shared with them: an item they may see, through a policy of its own or as its
-- owner, whose folder they may not list. Each step is kept apart (materialized), or the planner computes the permission
-- of every item in the company before filtering: the candidates first, then each of their folders decided once, then
-- each closed folder's access walked once and handed to its candidates through acl.granted_level, as
-- acl.subtree_permission_of does. An owned item in a folder the caller also owns is no candidate: its owner may
-- always list that folder, unless it lies under trash, where nothing in it is visible. The root's children are never
-- shared: the root has no permission row, and the top-level listing reaches every visible top-level folder.
create function acl.shared_permission_of_caller()
returns table (node_id bigint, company_id bigint, parent_id bigint, visible boolean, can_list boolean,
               can_read boolean, can_write boolean, can_delete boolean, can_assign boolean)
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with candidate as materialized (
    select item.node_id, item.company_id, item.parent_id, folder.parent_id as grandparent_id
    from acl.caller caller
    join node item on item.company_id = caller.company_id
    join node folder on folder.company_id = item.company_id and folder.node_id = item.parent_id
    where item.deleted_at is null
      and ((item.owner = caller.sub and folder.owner is distinct from caller.sub)
           or exists (select 1 from acl.access_policy own
                      where own.node_id = item.node_id
                        and own.level >= 1
                        and caller.attributes @> own.attributes))
  ), closed_folder as materialized (
    select candidate_folder.folder_id, candidate_folder.company_id
    from (select distinct candidate.parent_id as folder_id, candidate.grandparent_id, candidate.company_id
          from candidate) candidate_folder
    join acl.node_permission folder
      on folder.node_id = candidate_folder.folder_id and folder.parent_id = candidate_folder.grandparent_id
     and folder.company_id = candidate_folder.company_id
    where not folder.can_list
  ), closed_folder_access as materialized (
    select closed_folder.folder_id, passed.passes_down, passed.sets_policies, passed.owner_on_path, passed.under_trash
    from closed_folder
    join acl.caller caller on caller.company_id = closed_folder.company_id
    cross join lateral acl.folder_access(closed_folder.company_id, closed_folder.folder_id, caller.sub,
                                         caller.attributes) passed
  )
  select item.node_id,
         item.company_id,
         item.parent_id,
         granted.data_level >= 1,
         item.kind_rank = 0 and granted.data_level >= 1,
         granted.data_level >= 2,
         granted.data_level >= 3,
         granted.data_level >= 4,
         caller.role_level = 5 and granted.sets_policies
  from candidate
  join closed_folder_access above on above.folder_id = candidate.parent_id
  join node item on item.company_id = candidate.company_id and item.node_id = candidate.node_id
  join acl.caller caller on caller.company_id = item.company_id
  left join lateral acl.scope_level(item.node_id, caller.attributes) own on true
  cross join lateral (
    select coalesce(item.owner = caller.sub, false) as yes
  ) owns
  cross join lateral (
    select case when above.under_trash then 0
                else acl.granted_level(own.level, above.passes_down, above.owner_on_path, owns.yes,
                                       caller.role_level)
           end as data_level,
           not above.under_trash
             and acl.child_sets_policies(own.level, above.sets_policies, above.owner_on_path, owns.yes)
             as sets_policies
  ) granted
  where granted.data_level >= 1
$$;

create view acl.shared_permission with (security_invoker = true) as
  select * from acl.shared_permission_of_caller();

grant select on acl.shared_permission to ${appRole};

-- The application marks an item as trashed and takes the mark off again. It removes no row.
grant update (deleted_at) on node to ${appRole};

create index node_trashed on node (company_id) where deleted_at is not null;

-- Whether the caller holds delete on every live item inside a folder, at any depth. What is in the trash already
-- does not count, nor what lies below it: nobody reaches it, so nobody could hold delete on it. The walk enters
-- every live folder, also one the caller may not list: such a folder is itself an item they may not delete.
-- The levels are read without regard to trash above, so the answer is the same once the folder itself is marked,
-- which is when the removal is judged a second time.
-- Each folder's access is worked out once and kept apart (materialized): joined straight to the items, the check
-- of a folder of 20,000 items took 1.4 s instead of 20 ms.
create function acl.holds_delete_inside(p_company bigint, p_folder bigint) returns boolean
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with recursive live_folder as (
    select start.node_id, 0 as depth
    from node start
    where start.company_id = p_company and start.node_id = p_folder and start.kind_rank = 0
    union all
    select child.node_id, above.depth + 1
    from node child
    join live_folder above on child.parent_id = above.node_id
    where child.company_id = p_company
      and child.kind_rank = 0
      and child.deleted_at is null
      -- Bounded like the walks up: a folder that is its own ancestor would never be left.
      and above.depth < 1000
  ), accessed_folder as materialized (
    select folder.node_id, passed.passes_down, passed.owner_on_path
    from live_folder folder
    join acl.caller caller on caller.company_id = p_company
    cross join lateral acl.folder_access(p_company, folder.node_id, caller.sub, caller.attributes) passed
  )
  select not exists (
    select 1
    from accessed_folder above
    join acl.caller caller on caller.company_id = p_company
    join node item on item.company_id = p_company and item.parent_id = above.node_id
    left join lateral acl.scope_level(item.node_id, caller.attributes) own on true
    where item.deleted_at is null
      and acl.granted_level(own.level, above.passes_down, above.owner_on_path,
                            coalesce(item.owner = caller.sub, false), caller.role_level) < 4)
$$;

-- What decides whether the caller may trash an item: the level on it, whether it holds a live item, and the level
-- on everything inside. Read it for one item at a time: the last column walks the whole folder.
create view acl.removal_permission with (security_invoker = true) as
  select allowed.node_id,
         allowed.company_id,
         allowed.visible,
         allowed.can_delete,
         exists (select 1 from node child
                 where child.company_id = allowed.company_id
                   and child.parent_id = allowed.node_id
                   and child.deleted_at is null) as has_content,
         acl.holds_delete_inside(allowed.company_id, allowed.node_id) as can_delete_content
  from acl.node_permission allowed;

grant select on acl.removal_permission to ${appRole};

-- Whether the caller would see an item if nothing above it were in the trash, whether something above is, and
-- whether they may restore it: they would see it, nothing above is trashed, and they may write to its folder.
-- acl.node_permission cannot say the first: it gives an item below trash no level, so a restore could not tell a
-- trashed folder above from an item the caller may not see. The folder is the root for a top-level folder, which
-- has its own view. Read it for one item at a time: it walks the folder's path for every row.
create view acl.restore_permission with (security_invoker = true) as
  select item.node_id,
         item.company_id,
         item.parent_id,
         granted.data_level >= 1 as visible,
         passed.under_trash,
         granted.data_level >= 1
           and not passed.under_trash
           and coalesce(folder_allowed.can_write, root_allowed.can_write, false) as can_restore
  from node item
  join acl.caller caller on caller.company_id = item.company_id
  join node folder on folder.company_id = item.company_id and folder.node_id = item.parent_id
  cross join lateral acl.folder_access(folder.company_id, folder.node_id, caller.sub, caller.attributes) passed
  left join lateral acl.scope_level(item.node_id, caller.attributes) own on true
  cross join lateral (
    select acl.granted_level(own.level, passed.passes_down, passed.owner_on_path,
                             coalesce(item.owner = caller.sub, false), caller.role_level) as data_level
  ) granted
  left join acl.node_permission folder_allowed
    on folder_allowed.node_id = folder.node_id
   and folder_allowed.parent_id = folder.parent_id
   and folder_allowed.company_id = folder.company_id
  left join acl.root_permission root_allowed
    on root_allowed.node_id = folder.node_id
   and root_allowed.company_id = folder.company_id;

grant select on acl.restore_permission to ${appRole};

-- What the caller would hold on each trashed item they may restore, for the trash listing. It decides the same as
-- acl.restore_permission, a set at a time: read through that view, a page walked two folder paths for every
-- trashed item of the company, and one page of a trash of 20,000 items took more than five seconds. Each step is
-- kept apart (materialized), as in acl.shared_permission_of_caller: the trashed items first, then each folder
-- holding one decided once, then its access handed to its items through acl.granted_level.
create function acl.trash_permission_of_caller()
returns table (node_id bigint, company_id bigint, parent_id bigint, can_list boolean, can_read boolean,
               can_write boolean, can_delete boolean, can_assign boolean)
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with trashed as materialized (
    select item.node_id, item.company_id, item.parent_id
    from acl.caller caller
    join node item on item.company_id = caller.company_id
    where item.deleted_at is not null
  ), writable_folder as materialized (
    select folder.node_id as folder_id, passed.passes_down, passed.sets_policies, passed.owner_on_path
    from (select distinct trashed.parent_id, trashed.company_id from trashed) holding
    join node folder on folder.company_id = holding.company_id and folder.node_id = holding.parent_id
    join acl.caller caller on caller.company_id = folder.company_id
    cross join lateral acl.folder_access(folder.company_id, folder.node_id, caller.sub, caller.attributes) passed
    left join acl.node_permission folder_allowed
      on folder_allowed.node_id = folder.node_id
     and folder_allowed.parent_id = folder.parent_id
     and folder_allowed.company_id = folder.company_id
    left join acl.root_permission root_allowed
      on root_allowed.node_id = folder.node_id
     and root_allowed.company_id = folder.company_id
    where not passed.under_trash
      and coalesce(folder_allowed.can_write, root_allowed.can_write, false)
  )
  select item.node_id,
         item.company_id,
         item.parent_id,
         item.kind_rank = 0,
         granted.data_level >= 2,
         granted.data_level >= 3,
         granted.data_level >= 4,
         caller.role_level = 5 and granted.sets_policies
  from trashed
  join writable_folder above on above.folder_id = trashed.parent_id
  join node item on item.company_id = trashed.company_id and item.node_id = trashed.node_id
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
  where granted.data_level >= 1
$$;

create view acl.trash_permission with (security_invoker = true) as
  select * from acl.trash_permission_of_caller();

grant select on acl.trash_permission to ${appRole};

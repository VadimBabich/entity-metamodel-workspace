-- A live item under a trashed folder gets no access: the access walk already visits every folder above it. The item's
-- own trash mark stays a query filter, so a trash view can still list it.
drop view acl.node_permission;
drop function acl.folder_access(bigint, bigint, text, jsonb);

-- What a folder passes down: the higher of the best scope up to the caller's highest owned folder and the nearest
-- scope above it, so a policy never lowers its owner and raises them only if it matches them. With no scope on the
-- path the level is none: a higher default would open a company without policies to everyone.
create function acl.folder_access(p_company bigint, p_folder bigint, p_sub text, p_attributes jsonb,
                                  out passes_down smallint, out sets_policies boolean, out owner_on_path boolean,
                                  out under_trash boolean)
language sql stable set search_path = pg_catalog, public as $$
  with recursive path as (
    select folder.node_id, folder.parent_id, folder.owner, folder.deleted_at, 0 as depth
    from node folder
    where folder.company_id = p_company and folder.node_id = p_folder
    union all
    select above.node_id, above.parent_id, above.owner, above.deleted_at, path.depth + 1
    from node above
    join path on above.node_id = path.parent_id
    -- Looks redundant: a path ends at the root. Should a write ever make a folder its own ancestor, the walk would
    -- not end without it, and every read of an item below would keep its connection.
    where path.depth < 1000
  ),
  scoped as (
    select path.depth, coalesce(path.owner = p_sub, false) as owns, scope.level
    from path
    left join lateral acl.scope_level(path.node_id, p_attributes) scope on true
  ),
  highest_owned as (
    select coalesce(max(depth) filter (where owns), -1) as depth from scoped
  ),
  folded as (
    select greatest(
             (select max(scoped.level) from scoped where scoped.depth <= highest_owned.depth),
             coalesce((select scoped.level from scoped
                       where scoped.level is not null and scoped.depth > highest_owned.depth
                       order by scoped.depth limit 1), 0)) as level,
           highest_owned.depth >= 0 as owner_on_path
    from highest_owned
  )
  select least(folded.level, 4)::smallint,
         folded.owner_on_path or folded.level = 5,
         folded.owner_on_path,
         exists (select 1 from path where path.deleted_at is not null)
  from folded
$$;

-- The level the caller holds on a child of a folder whose access is known: the child's own scope against what the
-- folder passes down, under the role's ceiling. Every read that decides access states it through this function.
create function acl.granted_level(own_level smallint, passes_down smallint, owner_on_path boolean, owns boolean,
                                  role_level smallint)
returns smallint immutable language sql as $$
  select least(acl.child_data_level(own_level, passes_down, owner_on_path, owns), least(role_level, 4))::smallint
$$;

-- Joined to node on id, parent and company: on the id alone the planner walks the folder's path once per row.
create view acl.node_permission with (security_invoker = true) as
  select item.node_id,
         item.company_id,
         item.parent_id,
         granted.data_level >= 1 as visible,
         item.kind_rank = 0 and granted.data_level >= 1 as can_list,
         granted.data_level >= 2 as can_read,
         granted.data_level >= 3 as can_write,
         granted.data_level >= 4 as can_delete,
         caller.role_level = 5 and granted.sets_policies as can_assign
  from node item
  join acl.caller caller on caller.company_id = item.company_id
  join node folder on folder.company_id = item.company_id and folder.node_id = item.parent_id
  cross join lateral acl.folder_access(folder.company_id, folder.node_id, caller.sub, caller.attributes) passed
  left join lateral acl.scope_level(item.node_id, caller.attributes) own on true
  cross join lateral (
    select coalesce(item.owner = caller.sub, false) as yes
  ) owns
  cross join lateral (
    select case when passed.under_trash then 0
                else acl.granted_level(own.level, passed.passes_down, passed.owner_on_path, owns.yes,
                                       caller.role_level)
           end as data_level,
           not passed.under_trash
             and acl.child_sets_policies(own.level, passed.sets_policies, passed.owner_on_path, owns.yes)
             as sets_policies
  ) granted;

grant select on acl.node_permission to ${appRole};

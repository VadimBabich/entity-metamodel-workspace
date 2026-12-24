-- While the owner of an item or of a folder is inactive, a caller who stands in has that owner's place: the floor
-- on the item, the right to set its policies, and the protection from being lowered. Policies still match the
-- caller as themselves, so one that names the owner gives a stand-in nothing.
--
-- The redefinitions below differ from the ones they replace only in asking acl.holds_owners_place. The reasons for
-- their shapes are in V11, V16, V17, V20, V27 and V31.

-- By subject and not by user row: a user who never signed in can be marked. No row security: the caller is checked
-- against it before a transaction names a company.
create table inactive_user (
  inactive_user_id bigint      generated always as identity (maxvalue 9007199254740991),
  company_id       bigint      not null,
  sub              text        not null,
  marked_by        text        not null,
  marked_at        timestamptz not null default now(),
  constraint inactive_user_pkey primary key (inactive_user_id),
  constraint inactive_user_company_id_sub_key unique (company_id, sub),
  constraint inactive_user_company_id_fkey foreign key (company_id) references company (company_id) on delete restrict
);

grant select, delete on inactive_user to ${appRole};
grant insert (company_id, sub, marked_by) on inactive_user to ${appRole};

-- The application never wrote the column, and the mark above replaces it: left in place, a row disabled by hand
-- would look refused and be served. A user disabled by hand stays refused, in the company their row is in.
insert into inactive_user (company_id, sub, marked_by)
select company_id, sub, 'system:migration' from app_user where not enabled;

alter table app_user drop column enabled;

-- An owner is inactive in a company that marked them, or while their row is in another company. A user without a
-- row and without a mark is not: an item seeded for someone who has not signed in yet is still theirs.
-- Declared cheaper than it is: functions that use ownership more than once are inlined only while the argument's
-- estimated cost is small. At the default cost listings took three times as long, for every caller.
create function acl.owner_is_inactive(p_company bigint, p_owner text) returns boolean
language sql stable cost 1 set search_path = pg_catalog, public, pg_temp as $$
  select exists (select 1
                 from inactive_user mark
                 where mark.company_id = p_company and mark.sub = p_owner)
      or exists (select 1
                 from app_user owner_row
                 where owner_row.sub = p_owner and owner_row.company_id <> p_company)
$$;

-- Without SET options, so that PostgreSQL inlines it: a caller who does not stand in then pays for one comparison
-- a row. The CASE must stay: from "stands in AND is inactive" the planner takes the lookup out as a filter of its
-- own and runs it for every item of the company, whoever the caller is.
create function acl.holds_owners_place(p_owner text, p_company bigint, p_sub text, p_stands_in boolean)
returns boolean
language sql stable as $$
  select coalesce(p_owner = p_sub, false)
      or case when p_stands_in then acl.owner_is_inactive(p_company, p_owner) else false end
$$;

-- The stand-in's setting is the only one that may be missing: without it the caller does not stand in.
create or replace view acl.caller with (security_invoker = true) as
  select settings.sub,
         settings.company_id::bigint as company_id,
         settings.attributes::jsonb as attributes,
         settings.role_level::smallint as role_level,
         coalesce(settings.stands_in = 'true', false) as stands_in
  from (select nullif(current_setting('workspace.caller', true), '') as sub,
               nullif(current_setting('workspace.company_id', true), '') as company_id,
               nullif(current_setting('workspace.attributes', true), '') as attributes,
               nullif(current_setting('workspace.role_level', true), '') as role_level,
               nullif(current_setting('workspace.stands_in', true), '') as stands_in) settings
  where settings.sub is not null
    and settings.company_id is not null
    and settings.attributes is not null
    and settings.role_level is not null
    and settings.role_level in ('0', '1', '2', '3', '4', '5')
    and settings.attributes::jsonb ->> 'sub' = settings.sub;

create or replace function acl.folder_access(p_company bigint, p_folder bigint, p_sub text, p_attributes jsonb,
                                  out passes_down smallint, out sets_policies boolean, out owner_on_path boolean,
                                  out under_trash boolean)
language sql stable set search_path = pg_catalog, public, pg_temp as $$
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
  -- Read here and not passed in: a fifth argument would be a new function, and every view over this one would
  -- have to be dropped for it.
  standing_in as (
    select coalesce((select caller.stands_in from acl.caller caller), false) as yes
  ),
  scoped as (
    select path.depth,
           acl.holds_owners_place(path.owner, p_company, p_sub, standing_in.yes) as owns,
           scope.level
    from path
    cross join standing_in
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

create or replace view acl.node_permission with (security_invoker = true) as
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
    select acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in) as yes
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

create or replace function acl.listable_folders(p_folder bigint, p_depth integer, p_limit integer)
returns setof acl.listable_folder
language plpgsql stable set search_path = pg_catalog, public, pg_temp as $$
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
                              acl.holds_owners_place(child.owner, child.company_id, caller.sub, caller.stands_in),
                              caller.role_level) >= 1
      limit rows_left);
  end loop;
end
$$;

create or replace function acl.subtree_permission_of(p_folder bigint)
returns table (node_id bigint, company_id bigint, parent_id bigint, visible boolean, can_list boolean,
               can_read boolean, can_write boolean, can_delete boolean, can_assign boolean)
language sql stable set search_path = pg_catalog, public, pg_temp as $$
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
    select acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in) as yes
  ) owns
  cross join lateral (
    select acl.granted_level(own.level, above.passes_down, above.owner_on_path, owns.yes, caller.role_level)
             as data_level,
           acl.child_sets_policies(own.level, above.sets_policies, above.owner_on_path, owns.yes) as sets_policies
  ) granted
$$;

create or replace function acl.shared_permission_of_caller()
returns table (node_id bigint, company_id bigint, parent_id bigint, visible boolean, can_list boolean,
               can_read boolean, can_write boolean, can_delete boolean, can_assign boolean)
language sql stable set search_path = pg_catalog, public, pg_temp as $$
  with candidate as materialized (
    select item.node_id, item.company_id, item.parent_id, folder.parent_id as grandparent_id
    from acl.caller caller
    join node item on item.company_id = caller.company_id
    join node folder on folder.company_id = item.company_id and folder.node_id = item.parent_id
    where item.deleted_at is null
      and ((acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in)
            and not acl.holds_owners_place(folder.owner, folder.company_id, caller.sub, caller.stands_in))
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
    select acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in) as yes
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

create or replace function acl.holds_delete_inside(p_company bigint, p_folder bigint) returns boolean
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
                            acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in),
                            caller.role_level) < 4)
$$;

create or replace view acl.restore_permission with (security_invoker = true) as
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
                             acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in),
                             caller.role_level) as data_level
  ) granted
  left join acl.node_permission folder_allowed
    on folder_allowed.node_id = folder.node_id
   and folder_allowed.parent_id = folder.parent_id
   and folder_allowed.company_id = folder.company_id
  left join acl.root_permission root_allowed
    on root_allowed.node_id = folder.node_id
   and root_allowed.company_id = folder.company_id;

create or replace function acl.trash_permission_of_caller()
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
    select acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in) as yes
  ) owns
  cross join lateral (
    select acl.granted_level(own.level, above.passes_down, above.owner_on_path, owns.yes, caller.role_level)
             as data_level,
           acl.child_sets_policies(own.level, above.sets_policies, above.owner_on_path, owns.yes) as sets_policies
  ) granted
  where granted.data_level >= 1
$$;

create or replace function acl.holds_delete_inside_with_trash(p_company bigint, p_folder bigint) returns boolean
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
                            acl.holds_owners_place(item.owner, item.company_id, caller.sub, caller.stands_in),
                            caller.role_level) < 4)
$$;

create or replace view acl.folder_branch with (security_invoker = true) as
  select folder.node_id,
         folder.company_id,
         not passed.under_trash and exists (
           select 1
           from node subfolder
           left join lateral acl.scope_level(subfolder.node_id, caller.attributes) own on true
           where subfolder.parent_id = folder.node_id
             and subfolder.kind_rank = 0
             and subfolder.deleted_at is null
             and acl.granted_level(own.level, passed.passes_down, passed.owner_on_path,
                                   acl.holds_owners_place(subfolder.owner, subfolder.company_id, caller.sub,
                                                          caller.stands_in),
                                   caller.role_level) >= 1
         ) as has_subfolders
  from node folder
  join acl.caller caller on caller.company_id = folder.company_id
  cross join lateral acl.folder_access(folder.company_id, folder.node_id, caller.sub, caller.attributes) passed
  where folder.kind_rank = 0;

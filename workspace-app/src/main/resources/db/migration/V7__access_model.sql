alter table node add column owner text;

update node set owner = created_by;

alter table node alter column created_by drop not null;

insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
select company_id, null, 0, '', null, null from company;

-- Existing items carry no policy, so once a company's default is written they are open to the whole company at
-- delete, whatever grant hid them before: grants name groups and users, which no policy attribute can express.
update node set parent_id = root.node_id
from node root
where node.company_id = root.company_id
  and node.parent_id is null
  and node.created_by is not null
  and root.parent_id is null
  and root.created_by is null;

-- Only the root folder has no parent, and it has neither creator nor owner.
alter table node add constraint node_parent_id_created_by_owner_check
  check ((parent_id is null) = (created_by is null) and (parent_id is null) = (owner is null));

create unique index node_one_root on node (company_id) where parent_id is null;

drop index node_top_level;

-- Companies are created by seeds and fixtures after the migrations have run, so the root cannot be written here alone.
create function company_root_folder() returns trigger
language plpgsql set search_path = pg_catalog, public as $$
begin
  insert into node (company_id, parent_id, kind_rank, name, created_by, owner)
  values (new.company_id, null, 0, '', null, null);

  return null;
end
$$;

create trigger company_root_folder after insert on company
  for each row execute function company_root_folder();

create table acl.access_policy (
  access_policy_id bigint      generated always as identity (maxvalue 9007199254740991),
  company_id       bigint      not null,
  node_id          bigint      not null,
  attributes       jsonb       not null default '{}',
  level            smallint    not null,
  -- null for a company default, which no user set
  set_by           text,
  set_at           timestamptz not null default now(),
  constraint access_policy_pkey primary key (access_policy_id),
  constraint access_policy_node_id_attributes_key unique (node_id, attributes),
  constraint access_policy_company_id_node_id_fkey foreign key (company_id, node_id)
    references node (company_id, node_id) on delete restrict,
  constraint access_policy_attributes_check check (jsonb_typeof(attributes) = 'object'),
  constraint access_policy_level_check check (level between 0 and 5)
);

grant select on acl.access_policy to ${appRole};

create function acl.write_default_policy(p_company bigint) returns void
language sql set search_path = pg_catalog, public as $$
  insert into acl.access_policy (company_id, node_id, attributes, level)
  select root.company_id, root.node_id, '{}', 4
  from node root
  where root.company_id = p_company
    and root.parent_id is null
    and not exists (select 1 from acl.access_policy existing where existing.node_id = root.node_id)
$$;

-- No row when the scope has no policy at all; 0 when it has policies and the caller matches none of them. A set
-- without SET options, so that PostgreSQL inlines it into each FROM clause: called per row it multiplied the cost.
create function acl.scope_level(p_node bigint, p_attributes jsonb) returns table (level smallint)
language sql stable as $$
  select coalesce(max(policy.level) filter (where p_attributes @> policy.attributes), 0)::smallint
  from acl.access_policy policy
  where policy.node_id = p_node
  having count(*) > 0
$$;

-- What a folder passes down: the higher of the best scope up to the caller's highest owned folder and the nearest
-- scope above it, so a policy never lowers its owner and raises them only if it matches them. With no scope on the
-- path the level is none: a higher default would open a company without policies to everyone.
create function acl.folder_access(p_company bigint, p_folder bigint, p_sub text, p_attributes jsonb,
                                  out passes_down smallint, out sets_policies boolean, out owner_on_path boolean)
language sql stable set search_path = pg_catalog, public as $$
  with recursive path as (
    select folder.node_id, folder.parent_id, folder.owner, 0 as depth
    from node folder
    where folder.company_id = p_company and folder.node_id = p_folder
    union all
    select above.node_id, above.parent_id, above.owner, path.depth + 1
    from node above
    join path on above.node_id = path.parent_id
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
         folded.owner_on_path
  from folded
$$;

create function acl.child_data_level(own_level smallint, passed_down smallint, owner_on_path boolean, owns boolean)
returns smallint immutable language sql as $$
  select (case when own_level is null then greatest(passed_down, case when owns then 1 else 0 end)
               when owner_on_path or owns then greatest(least(own_level, 4), passed_down, case when owns then 1 else 0 end)
               else least(own_level, 4) end)::smallint
$$;

create function acl.child_sets_policies(own_level smallint, passed_down boolean, owner_on_path boolean, owns boolean)
returns boolean immutable language sql as $$
  select owner_on_path or owns or coalesce(own_level = 5, passed_down)
$$;

-- No row unless all four settings are present: a missing role level would otherwise lift the role's ceiling,
-- since least() ignores a null. No row either unless the attributes' sub is the caller: policies and ownership
-- must name one user.
create view acl.caller with (security_invoker = true) as
  select settings.sub,
         settings.company_id::bigint as company_id,
         settings.attributes::jsonb as attributes,
         settings.role_level::smallint as role_level
  from (select nullif(current_setting('workspace.caller', true), '') as sub,
               nullif(current_setting('workspace.company_id', true), '') as company_id,
               nullif(current_setting('workspace.attributes', true), '') as attributes,
               nullif(current_setting('workspace.role_level', true), '') as role_level) settings
  where settings.sub is not null
    and settings.company_id is not null
    and settings.attributes is not null
    and settings.role_level is not null
    and settings.role_level in ('0', '1', '2', '3', '4', '5')
    and settings.attributes::jsonb ->> 'sub' = settings.sub;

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
    select least(acl.child_data_level(own.level, passed.passes_down, passed.owner_on_path, owns.yes),
                 least(caller.role_level, 4)) as data_level,
           acl.child_sets_policies(own.level, passed.sets_policies, passed.owner_on_path, owns.yes) as sets_policies
  ) granted;

grant select on acl.caller, acl.node_permission to ${appRole};

-- Counts the changes of a row, so that a write can state the revision it read and change nothing when another came
-- first. A trigger, so that every writer follows one rule: the application, a seed and the version trigger alike.
alter table node add column revision bigint not null default 0;

create function node_update_raises_revision() returns trigger
language plpgsql set search_path = pg_catalog, public, pg_temp as $$
begin
  new.revision := old.revision + 1;

  return new;
end
$$;

create trigger node_update_raises_revision before update on node
  for each row execute function node_update_raises_revision();

-- A rename is timed by the database, as creation is: an application clock behind it would break
-- node_modified_at_check. Never moved back, because a version may carry a later time than now.
create function node_rename_is_a_modification() returns trigger
language plpgsql set search_path = pg_catalog, public, pg_temp as $$
begin
  new.modified_at := greatest(now(), old.modified_at);

  return new;
end
$$;

create trigger node_rename_is_a_modification before update of name on node
  for each row execute function node_rename_is_a_modification();

-- By column: the application writes what a new folder is made of and what a rename changes. It moves, trashes and
-- hands over nothing, and sets no column the database fills.
grant insert (company_id, parent_id, kind_rank, name, size_bytes, media_kind, user_metadata, created_by, owner)
  on node to ${appRole};
grant update (name, modified_by) on node to ${appRole};

-- acl.node_permission joins an item to its parent, so it has no row for a root. What the root passes down, under
-- the role's ceiling, is what the caller holds on it: a root has no owner and no folder above.
create view acl.root_permission with (security_invoker = true) as
  select root.node_id,
         root.company_id,
         acl.granted_level(null, passed.passes_down, false, false, caller.role_level) >= 3 as can_write
  from node root
  join acl.caller caller on caller.company_id = root.company_id
  cross join lateral acl.folder_access(root.company_id, root.node_id, caller.sub, caller.attributes) passed
  where root.parent_id is null;

grant select on acl.root_permission to ${appRole};

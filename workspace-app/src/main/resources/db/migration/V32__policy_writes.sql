-- By column: the id and the time are the database's, and a set policy keeps its item and its attributes.
grant insert (company_id, node_id, attributes, level, set_by) on acl.access_policy to ${appRole};
grant update (level, set_by) on acl.access_policy to ${appRole};
grant delete on acl.access_policy to ${appRole};

-- A level is timed by the database, as the policy's creation is: an update cannot send now().
create function acl.policy_level_is_set_now() returns trigger
language plpgsql set search_path = pg_catalog, pg_temp as $$
begin
  new.set_at := now();

  return new;
end
$$;

create trigger policy_level_is_set_now before update of level on acl.access_policy
  for each row execute function acl.policy_level_is_set_now();

-- No operation changes a company's default, which sits on its root. The grants above cannot tell a root from any
-- other item, and a second row policy would hide the default from the access views. As security definer, current_user
-- is the owning role, which alone writes a default, and session_user is whoever asked.
create function acl.root_policies_are_the_owning_roles() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
declare
  scope_id constant bigint := coalesce(new.node_id, old.node_id);
begin
  if session_user <> current_user
     and exists (select 1 from node scope where scope.node_id = scope_id and scope.parent_id is null) then
    raise exception 'a policy on a root folder is the company''s default, which no operation changes'
      using errcode = 'insufficient_privilege';
  end if;

  return null;
end
$$;

create trigger root_policies_are_the_owning_roles after insert or update or delete on acl.access_policy
  for each row execute function acl.root_policies_are_the_owning_roles();
